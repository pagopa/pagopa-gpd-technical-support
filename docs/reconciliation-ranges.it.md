# GPD Technical Support — Guida alle API e al recupero

[English version](reconciliation-ranges.md)

Questa guida descrive le API implementate da `pagopa-gpd-technical-support`, il worker persistente per intervalli e i dati Cosmos utili per gestire e verificare la riconciliazione. Gli esempi sono illustrativi: sostituire date e identificativi con quelli dell'esecuzione desiderata. I timestamp sono in UTC.

## 1. API disponibili e accesso

I percorsi seguenti sono relativi alla radice dell'applicazione. In locale la radice predefinita è `http://localhost:8080`. Attraverso APIM occorre anteporre la base URL dell'ambiente:

| Ambiente | Base URL APIM |
| --- | --- |
| DEV | `https://api.dev.platform.pagopa.it/gpd-technical-support/v1` |
| UAT | `https://api.uat.platform.pagopa.it/gpd-technical-support/v1` |
| PROD | `https://api.platform.pagopa.it/gpd-technical-support/v1` |

| Metodo e percorso | Scopo | Risposta positiva | Pubblicazione |
| --- | --- | --- | --- |
| `POST /internal/position-status-reconciliation/ranges` | Persistenza di un intervallo inclusivo da elaborare tramite worker | `202`, riepilogo dell'intervallo | Contratto delle API di business generato / APIM |
| `GET /internal/position-status-reconciliation/ranges/{executionId}` | Lettura dell'avanzamento | `200`, riepilogo dell'intervallo | Contratto delle API di business generato / APIM |
| `POST /internal/position-status-reconciliation` | Invio diretto di riconciliazioni giornaliere | `202`, accettazione e riferimenti alle run | Contratto delle API di business generato / APIM |
| `GET /info` | Nome, versione e ambiente dell'applicazione | `200`, informazioni applicative | Controller runtime; escluso dalla selezione del generatore attuale |

Il controller dei range richiede `reconciliation.cosmos.enabled=true` (valore predefinito applicativo attuale). Se disabilitato, le relative route non vengono registrate.

Per l'avanzamento utilizzare la GET del range; per i dettagli utilizzare un accesso autorizzato a Cosmos.

## 2. Come funziona il recupero di un intervallo

1. La POST del range valida la richiesta e persiste un riepilogo su Cosmos. HTTP `202` indica accettazione, non completamento.
2. Un worker persistente separato individua i riepiloghi `CREATED` e `RUNNING` del proprio ambiente.
3. Il worker acquisisce una lease rinnovabile ed elabora l'intervallo una giornata alla volta.
4. Verifica l'eventuale run giornaliera esistente. Una run `DONE` valida può essere riutilizzata; quando serve una nuova sottomissione, il worker invoca l'API giornaliera con `force: false`.
5. Il riconciliatore giornaliero legge le candidate APD, cerca eventi positivi su Biz, invoca il flusso di recupero PAY di GPD e persiste risultati e report.
6. Il worker associa la run giornaliera al range e registra il checkpoint completato insieme all'avanzamento del riepilogo in un'unica transazione Cosmos.
7. Dopo l'ultima giornata il range diventa `COMPLETED` e la lease viene rilasciata.

Il processo API e il worker sono Deployment separati. Il worker deve essere attivo perché un intervallo in coda avanzi. Ogni processo worker gestisce un intervallo alla volta; le lease coordinano la proprietà del singolo range. Non costituiscono un blocco globale tra intervalli distinti con date o servizi sovrapposti.

## 3. Avviare un intervallo

### 3.1 Scegliere date e servizi

`from` e `to` sono date di calendario inclusive, nel formato `YYYY-MM-DD`, con `from <= to`. Si applica il ritardo minimo configurato: per impostazione predefinita l'ultima giornata ammessa è ieri, secondo l'orologio UTC dell'applicazione. I servizi supportati sono `ACA`, `GPD` e `WISP`; selezionare solo quelli da recuperare.

Il ritardo minimo è configurabile tramite `RECONCILIATION_MIN_PROCESSING_DELAY_DAYS` (default `1`).

`environment` viene determinato dal server e non va incluso nella richiesta. L'API dei range non espone `force`. A differenza dell'API giornaliera diretta, la durata complessiva del range non è limitata dalla finestra massima giornaliera: il worker invia una giornata per volta.

Il recupero può invocare PAY e modificare lo stato di posizioni debitorie e opzioni di pagamento. Una giornata senza candidate ammissibili può completarsi correttamente con tutti i contatori a zero.

### 3.2 Header di autenticazione e idempotenza

Nelle chiamate attraverso APIM utilizzare i seguenti header:

| Header | Utilizzo |
| --- | --- |
| `Ocp-Apim-Subscription-Key` | Subscription key valida per l'ambiente scelto; negli esempi DEV è indicata come `<SUBKEY>` |
| `Content-Type: application/json` | Formato del body delle POST |
| `Idempotency-Key` | Obbligatorio sulla POST dei range: da 1 a 128 caratteri ASCII visibili, senza spazi |

Scegliere una chiave per ogni operazione desiderata e conservarla insieme al body. Un retry della stessa operazione deve utilizzare la stessa chiave e gli stessi parametri; una chiave diversa identifica una nuova richiesta di intervallo. La GET di avanzamento non richiede `Idempotency-Key`.

### 3.3 Inviare la richiesta

Richiesta:

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation/ranges HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Idempotency-Key: range-dev-example-001
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"]
}
```

Campi del body:

| Campo | Significato |
| --- | --- |
| `from` | Prima giornata da elaborare, inclusa, nel formato `YYYY-MM-DD` |
| `to` | Ultima giornata da elaborare, inclusa; deve essere uguale o successiva a `from` |
| `serviceTypes` | Selezione dei servizi da riconciliare: `ACA`, `GPD`, `WISP`; i servizi vengono normalizzati eliminando duplicati e ordinandoli |

Risposta attesa: **HTTP 202 Accepted**. Header `Location` di esempio: `ranges/11111111-2222-3333-8444-555555555555`.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "CREATED",
  "currentDay": "2026-01-20",
  "totalDays": 2,
  "completedDays": 0,
  "remainingDays": 2,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:00Z",
  "completedAt": null,
  "lastError": {}
}
```

La risposta include un `Location` relativo, ad esempio `ranges/11111111-2222-3333-8444-555555555555`. Il worker potrebbe avere già fatto avanzare l'intervallo prima della risposta: `CREATED` non è l'unico stato ammissibile in una risposta positiva.

Se la connessione va in timeout, ripetere **la stessa richiesta con la stessa chiave**. Non generare una nuova chiave solo perché la risposta non è arrivata.

### 3.4 Verificare l'avanzamento

L'UUID del range restituito dalla POST è l'identificativo da usare nella GET. È diverso dagli identificativi delle run giornaliere.

Richiesta, senza body:

```http
GET /gpd-technical-support/v1/internal/position-status-reconciliation/ranges/11111111-2222-3333-8444-555555555555 HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
```

Risposta attesa durante l'elaborazione: **HTTP 200 OK**.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "RUNNING",
  "currentDay": "2026-01-21",
  "totalDays": 2,
  "completedDays": 1,
  "remainingDays": 1,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:10Z",
  "completedAt": null,
  "lastError": {}
}
```

Ripetere periodicamente questa GET per leggere l'avanzamento. Se lo stato è `CREATED` o `RUNNING`, l'elaborazione non è ancora conclusa. Interrompere il monitoraggio automatico quando lo stato diventa `COMPLETED`, `FAILED` o `BLOCKED` e interpretare l'esito secondo la sezione 4.

La chiusura del client o un timeout della chiamata GET non annullano il recupero. Non ripetere la POST per conoscere l'avanzamento.

### 3.5 Controllare completamento e risultati di business

Ripetendo la stessa GET dopo il completamento, la risposta attesa è **HTTP 200 OK** con il seguente body:

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "COMPLETED",
  "currentDay": null,
  "totalDays": 2,
  "completedDays": 2,
  "remainingDays": 0,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:20Z",
  "completedAt": "2026-12-16T10:00:20Z",
  "lastError": {}
}
```

Verificare identità, ambiente, date e servizi restituiti. Per `COMPLETED` ci si aspetta `completedDays == totalDays`, `remainingDays == 0`, `currentDay == null` e `completedAt` valorizzato.

Per la verifica dettagliata seguire il riferimento dal checkpoint Cosmos di ogni giornata alla run giornaliera e ai report (sezione 7). Il completamento indica che tutte le giornate hanno superato la validazione del checkpoint; non significa che ogni candidata abbia un evento positivo o richieda PAY.

## 4. Campi della risposta e stati del range

| Campo | Significato |
| --- | --- |
| `executionId` | UUID del range; identificativo per la GET e partition key del container dei range |
| `environment` | Ambiente selezionato dal server (`dev`, `uat`, `prod`) |
| `from`, `to`, `serviceTypes` | Ambito immutabile; servizi senza duplicati e ordinati |
| `status` | Stato dell'orchestrazione, non della posizione debitoria |
| `currentDay` | Giornata attualmente coordinata; `null` dopo il completamento |
| `totalDays` | Numero inclusivo di giornate di calendario |
| `completedDays` | Giornate il cui checkpoint è stato persistito |
| `remainingDays` | Giornate ancora senza checkpoint; include quella corrente |
| `createdAt`, `updatedAt` | Creazione e ultimo aggiornamento persistito, in UTC |
| `completedAt` | Timestamp di completamento; altrimenti `null` |
| `lastError` | `{}` quando assente; altrimenti dettagli come `code`, `message`, `day`, `at` |

I contatori giornalieri del range non rappresentano una percentuale di posizioni elaborate: una giornata consistente può richiedere tempo senza incrementare `completedDays`.

| Stato del range | Significato | Azione operativa |
| --- | --- | --- |
| `CREATED` | Richiesta persistita, in attesa di acquisizione | Monitorare; se rimane in coda verificare il worker |
| `RUNNING` | Intervallo avviato con giornate ancora da completare | Controllare giornata corrente e run; questo stato da solo non prova che un worker sia attivo |
| `COMPLETED` | Tutte le giornate hanno il checkpoint | Verificare contatori/report quando necessario |
| `FAILED` | Run giornaliera fallita oppure rifiuto definitivo della sottomissione da parte dell'API | Consultare `lastError`, errori della run e log |
| `BLOCKED` | Impossibile avanzare in sicurezza: ad esempio sottomissione ambigua, run cambiata, timeout o contatori invalidi | Verificare dispatch persistito, run e log prima di intervenire |

Il worker individua solo intervalli `CREATED` e `RUNNING`. Ripetere la POST non riavvia intervalli `FAILED`, `BLOCKED` o `COMPLETED`. `STOPPED` è un risultato interno del worker, non uno stato persistito del range.

Esempio di risposta della stessa GET quando una run giornaliera è fallita: **HTTP 200 OK**. La lettura della risorsa è riuscita; il fallimento dell'elaborazione è indicato da `status` e `lastError` nel body.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "FAILED",
  "currentDay": "2026-01-21",
  "totalDays": 2,
  "completedDays": 1,
  "remainingDays": 1,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:15Z",
  "completedAt": null,
  "lastError": {
    "code": "DAILY_RUN_FAILED",
    "message": "Inspect the failed daily run",
    "day": "2026-01-21",
    "at": "2026-12-16T10:00:15Z"
  }
}
```

| Campo di `lastError` | Significato |
| --- | --- |
| `code` | Codice diagnostico che identifica la causa dell'arresto |
| `message` | Descrizione del problema |
| `day` | Giornata interessata |
| `at` | Timestamp UTC della registrazione dell'errore |

Altri codici diagnostici comprendono `API_REJECTED`, `PREPARED_RUN_NOT_FOUND`, `SUBMISSION_UNKNOWN`, `DAILY_TIMEOUT` e `INVALID_DAILY_RESULT`. `DAILY_TIMEOUT` interrompe il monitoraggio da parte del range; non annulla una riconciliazione giornaliera già in corso.

## 5. Idempotenza e risposte HTTP attese

| Richiesta | Risultato atteso |
| --- | --- |
| Nuova chiave e parametri validi | `202`, intervallo persistito |
| Stessa chiave, stesse date e stessi servizi normalizzati | `202`, stesso `executionId` e `createdAt`, avanzamento corrente |
| Stessa chiave, cambia solo ordine o duplicazione dei servizi | Stesso range dopo normalizzazione |
| Stessa chiave, date o selezione effettiva dei servizi diverse | `409`; parametri del range esistente invariati |
| Stessa richiesta dopo completamento o fallimento | Restituzione del range esistente, senza reset |
| Chiave diversa, stesso ambito | Nuovo range; le run giornaliere esistenti possono comunque essere riutilizzate |
| Chiave assente/invalida, date invalide o servizi non ammessi | `400` |
| GET con UUID sconosciuto o range di un altro ambiente | `404` |
| GET con UUID malformato | `400` |
| Credenziale gateway assente/invalida | Errore di autenticazione/autorizzazione del gateway, tipicamente `401` o `403` |
| Errore infrastrutturale o non gestito | Errore server; verificare i log e riutilizzare la chiave originale per un eventuale retry |

Gli errori applicativi utilizzano i campi `ProblemJson`: `title` (sintesi del problema), `status` (codice HTTP) e `detail` (spiegazione specifica). Gli errori del gateway possono avere un formato diverso.

### 5.1 Esempio di conflitto della chiave di idempotenza

Dopo aver creato il range della sezione 3, riutilizzare la stessa chiave cambiando `to` produce un conflitto:

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation/ranges HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Idempotency-Key: range-dev-example-001
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-22",
  "serviceTypes": ["GPD"]
}
```

Risposta attesa: **HTTP 409 Conflict**. Body illustrativo nel formato `ProblemJson`; i testi di `title` e `detail` dipendono dall'errore restituito dall'applicazione:

```json
{
  "title": "Conflict",
  "status": 409,
  "detail": "La chiave di idempotenza è già associata a un intervallo con parametri diversi."
}
```

| Campo di errore | Significato |
| --- | --- |
| `title` | Sintesi del problema |
| `status` | Codice HTTP dell'errore; distinto dallo stato del range |
| `detail` | Descrizione della causa specifica |

Il range originale non viene modificato. Per ritentare la richiesta originale ripristinare il body originale e conservare la chiave; per richiedere un nuovo intervallo utilizzare una nuova chiave.

Combinazioni diverse di servizi producono chiavi logiche giornaliere diverse: `GPD` e `GPD|WISP` sono distinte anche nella stessa giornata. Questo non garantisce che le candidate siano disgiunte. Evitare recuperi sovrapposti senza aver verificato le run esistenti.

## 6. API diretta di riconciliazione giornaliera

`POST /internal/position-status-reconciliation` avvia o valuta run giornaliere senza creare riepilogo e checkpoint di un range. Per orchestrare più giornate con avanzamento persistente preferire la POST dei range.

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-20",
  "serviceTypes": ["GPD"],
  "force": false
}
```

Il body utilizza `from`, `to` e `serviceTypes` con il significato descritto nella sezione 3. In aggiunta, `force` permette di richiedere una nuova esecuzione per una giornata già `DONE`; il valore predefinito è `false`. Non sostituisce una run ancora `CREATED` o `RUNNING`.

Risposta attesa: **HTTP 202 Accepted**.

```json
{
  "accepted": true,
  "runs": [
    {
      "day": "2026-01-20",
      "serviceTypes": ["GPD"],
      "logicalRunKey": "2026-01-20__GPD",
      "executionId": "2026-01-20__GPD__20261216T100000Z",
      "status": "CREATED"
    }
  ]
}
```

`accepted` conferma la gestione della richiesta. `runs` contiene un riferimento per ogni giornata inclusa, non i risultati definitivi. L'API diretta può sottomettere più giornate in modo asincrono e non offre la gestione sequenziale dell'avanzamento del worker per intervalli.

| Campo della risposta giornaliera | Significato |
| --- | --- |
| `accepted` | Conferma che la richiesta è stata gestita; non indica il completamento |
| `runs` | Riferimenti alle run per le giornate richieste |
| `runs[].day` | Giornata della run |
| `runs[].serviceTypes` | Servizi normalizzati della run |
| `runs[].logicalRunKey` | Chiave logica composta da giornata e servizi; identifica il documento corrente |
| `runs[].executionId` | Identificativo del singolo tentativo giornaliero, utile per correlare report e log; distinto dall'UUID del range |
| `runs[].status` | Stato della run o esito `SKIPPED` quando viene riutilizzata una run conclusa |

Anche qui si applicano validazione delle date, servizi ammessi e ritardo minimo. La finestra massima predefinita della richiesta diretta è di **3 giorni**, configurabile tramite `RECONCILIATION_MAX_PROCESSING_WINDOW_DAYS`. `force` vale `false` se omesso. Il limite di 3 giorni è inclusivo: dal `2026-01-20` al `2026-01-22` sono 3 giorni; fino al `2026-01-23` sono 4 e, con il limite predefinito, la richiesta viene rifiutata con HTTP `400`. Il limite non si applica alla durata complessiva dei range.

| Run giornaliera esistente | `force: false` | `force: true` |
| --- | --- | --- |
| Nessuna | Crea e avvia una run | Crea e avvia una run |
| `CREATED` / `RUNNING` | Restituisce la run esistente; nessun avvio duplicato | Restituisce la run esistente; nessun avvio duplicato |
| `DONE` | Restituisce `SKIPPED` con l'execution ID esistente | Sostituisce con una nuova esecuzione e riavvia |
| `FAILED` | Può avviare una nuova esecuzione | Può avviare una nuova esecuzione |

Le richieste concorrenti vengono arbitrate con scritture condizionali Cosmos. La richiesta che perde la competizione può restituire lo stato corrente della run acquisita dall'altra. `SKIPPED` è l'esito di risposta per il riutilizzo: il documento persistito della run riuscita rimane `DONE`.

| Stato giornaliero | Significato |
| --- | --- |
| `CREATED` | Run creata, in attesa di elaborazione |
| `RUNNING` | Elaborazione giornaliera in corso |
| `DONE` | Processor giornaliero terminato; i contatori e i report possono comunque contenere errori su singole candidate |
| `FAILED` | Run fallita; consultare `errorCode`, `errorMessage` e log |
| `SKIPPED` | Esito nella risposta della POST quando una run `DONE` viene riutilizzata; il documento persistito rimane `DONE` |

Il worker del range rifiuta l'avanzamento se i contatori di errore tecnico non sono a zero e si arresta se osserva una run `FAILED`.

Se si ripete la chiamata dell'esempio con `force: false` dopo che la run è diventata `DONE`, la risposta attesa è **HTTP 202 Accepted**, con lo stesso identificativo giornaliero e `SKIPPED`:

```json
{
  "accepted": true,
  "runs": [
    {
      "day": "2026-01-20",
      "serviceTypes": ["GPD"],
      "logicalRunKey": "2026-01-20__GPD",
      "executionId": "2026-01-20__GPD__20261216T100000Z",
      "status": "SKIPPED"
    }
  ]
}
```

Non forzare una run giornaliera referenziata da un range attivo: la sostituzione cambia identità/ETag e può invalidare il collegamento. Per avere evidenza dello stato dettagliato e dei risultati consultare il relativo container.

## 7. Container Cosmos e identificativi

I nomi seguenti sono i valori predefiniti del progetto. Verificare la configurazione distribuita prima di accedere a un altro ambiente. I tre container di output appartengono al database **`gpd_db`** dell'account Cosmos di riconciliazione configurato; in DEV l'account è `pagopa-d-weu-gps-cosmos-account`.

| Container | Partition key | Informazioni contenute |
| --- | --- | --- |
| `gpd-reconciliation-range-runs` | `/executionId` | Riepiloghi dei range, lease/dispatch e checkpoint delle giornate completate |
| `gpd-reconciliation-runs` | `/day` | Run giornaliera corrente per giornata e servizi normalizzati, identità dell'esecuzione, stato, contatori ed errori |
| `gpd-reconciliation-reports` | `/pk` | Esiti dettagliati per opzione di pagamento, associati a una run giornaliera |
| `biz-events` nel database `db`, account Biz configurato | Definita dallo schema della sorgente Biz | Eventi di business in ingresso per la ricerca di evidenze positive; non output del riconciliatore |

L'account Biz è distinto dall'account di output della riconciliazione. Endpoint, database e container sono configurati tramite `RECONCILIATION_BIZ_COSMOS_*`. Il riconciliatore lo legge cercando `eventStatus = "DONE"` e corrispondenza tra identificativi di ente/avviso (`creditor.idPA`, `debtorPosition.noticeNumber`): gli eventi Biz non sono record di avanzamento. APD è PostgreSQL, non Cosmos, e fornisce posizioni/opzioni candidate. Il flusso PAY applica il recupero a GPD; i report non sostituiscono la verifica dello stato finale su APD quando necessaria.

### 7.1 Riepiloghi e checkpoint dei range

Nella partizione `<executionId del range>`:

- `id = "summary"`, `documentType = "RANGE"`: ambito immutabile, avanzamento, timestamp e `lastError`, oltre a `ownerId`, `leaseExpiresAt`, `heartbeatAt` e `currentDispatch`.
- `id = "day__2026-01-20"`, `documentType = "DAY"`: giornata completata, `serviceTypesKey`, `dispatchIntentId`, riferimento `dailyRun`, copia dei `dailyCounters` e timestamp di completamento.

`currentDispatch` persiste l'intenzione di sottomissione e la run giornaliera associata. Gli stati `PREPARED`, `ACKNOWLEDGED`, `OBSERVED` riguardano il tracciamento del dispatch, non lo stato del range. Consentono al worker di confrontare intenzione persistita e run già presente dopo un riavvio, evitando una nuova sottomissione alla cieca.

Il campo `dailyRun` del checkpoint contiene `container`, `partitionKey`, `id`, `executionId` ed `etag`. Seguire quel riferimento; non usare l'UUID del range come execution ID giornaliero. Aggiornamento del riepilogo e creazione del checkpoint avvengono in un transactional batch nella stessa partizione. Gli ETag proteggono gli aggiornamenti concorrenti e la coerenza degli snapshot.

Estratto di esempio di un checkpoint:

```json
{
  "id": "day__2026-01-20",
  "documentType": "DAY",
  "executionId": "11111111-2222-3333-8444-555555555555",
  "day": "2026-01-20",
  "serviceTypesKey": "GPD",
  "status": "COMPLETED",
  "dailyRun": {
    "container": "gpd-reconciliation-runs",
    "partitionKey": "2026-01-20",
    "id": "2026-01-20__GPD",
    "executionId": "2026-01-20__GPD__20261216T100000Z",
    "etag": "<COSMOS_ETAG>"
  },
  "dailyCounters": {
    "scanned": 10,
    "positiveEventsFound": 10,
    "reconciliationCases": 10,
    "recovered": 10,
    "notRecovered": 0,
    "manualRequired": 0,
    "technicalFailures": 0,
    "payExecuted": 10,
    "payFailed": 0
  }
}
```

### 7.2 Run giornaliere

Per una giornata e un insieme di servizi:

- Partition key: `2026-01-20`.

- `id` del documento / `logicalRunKey`: `2026-01-20__GPD`, oppure `2026-01-20__GPD|WISP` per la selezione combinata.

- `executionId` giornaliero: ad esempio `2026-01-20__GPD__20261216T100000Z`; non è un UUID.

Il documento contiene `status`, servizi, contatori di business, `createdAt`, `updatedAt`, `startedAt`, `completedAt`, `errorCode` ed `errorMessage`. È il documento corrente per quella chiave logica, non uno storico append-only di tutti i tentativi. Un rilancio consentito può sostituirlo con una diversa esecuzione. Conservare gli execution ID per correlare report/log e confrontare il riferimento del checkpoint prima di interpretare un documento cambiato.

### 7.3 Report

`pk = <giornata>__<serviceType>__<bucket>`, ad esempio `2026-01-20__GPD__3`. Il bucket si calcola come `CRC32(ec + "__" + nav) % reportPartitionBuckets`; il numero predefinito di bucket è 16. L'`id` del report è `<executionId giornaliero>__<paymentOptionId>`.

I campi comprendono `executionId` giornaliero, `logicalRunKey`, giornata/servizio, identificativi APD di posizione e opzione, `ec`, `nav`, `iuv`, `bizId`, stati iniziali `ppStatus`/`poStatus`, `reconciliationStatus`, `outcome`, `payInvoked`, `paySucceeded`, errori e timestamp.

| Stato del report | Significato |
| --- | --- |
| `RECOVERED` | Recupero PAY riuscito |
| `MANUAL_REQUIRED` | Categoria di gestione manuale prevista dal modello; consultare l'outcome |
| `TECHNICAL_FAILURE` | Errore di lookup Biz oppure PAY; consultare i campi di errore |

Il processor attuale invoca PAY per le candidate con evento positivo, comprese le posizioni ammissibili `INVALID` ed `EXPIRED`. Gli outcome tipici comprendono `POSITIVE_EVENT_FOUND_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_INVALID_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_EXPIRED_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_PAY_FAILED` e `BIZ_LOOKUP_FAILED`.

Le candidate senza evento positivo incrementano `scanned` ma non producono report di riconciliazione. Gli stati di posizione/opzione nel report descrivono la candidata letta prima del recupero: un report con `ppStatus = "EXPIRED"` e `RECOVERED` non dimostra che la posizione finale su APD sia ancora scaduta.

`ec` identifica l’ente creditore, `nav` il numero avviso, `iuv` l’identificativo univoco di versamento e `bizId` l’evento Biz sorgente. `payInvoked` indica se PAY è stata invocata; `paySucceeded` ne registra l’esito. Per i fallimenti, utilizzare `errorCode` ed `errorMessage` per la diagnosi.

### 7.4 Contatori e controlli di coerenza

| Contatore | Significato nell'implementazione attuale |
| --- | --- |
| `scanned` | Opzioni di pagamento candidate elaborate, non necessariamente posizioni distinte |
| `positiveEventsFound` | Candidate con evento positivo Biz |
| `reconciliationCases` | `recovered + manualRequired + technicalFailures` |
| `recovered` | Candidate recuperate correttamente |
| `notRecovered` | `manualRequired + technicalFailures` |
| `manualRequired` | Candidate classificate per gestione manuale |
| `technicalFailures` | Candidate con errori tecnici, inclusi i fallimenti PAY |
| `payExecuted` | Recuperi PAY riusciti; non è il numero complessivo di chiamate tentate |
| `payFailed` | Recuperi PAY falliti |

Contatori a zero durante `RUNNING` non provano che non sia stato svolto lavoro: quelli finali vengono persistiti alla conclusione o al fallimento della run. Una giornata vuota completata correttamente può avere tutti i contatori a zero.

La validazione del checkpoint richiede contatori non negativi, `technicalFailures == 0`, `payFailed == 0` e `notRecovered == manualRequired`. Casi manuali possono quindi coesistere con un range completato; errori tecnici ne bloccano l'avanzamento.

Per ogni giornata completata verificare: checkpoint `COMPLETED`; run referenziata `DONE`; execution ID giornaliero ed ETag corrispondenti; contatori del checkpoint uguali a quelli della run. La ricerca dei report deve usare l'execution ID **giornaliero**, non l'UUID del range.

Per un insieme illustrativo di 10 opzioni ammissibili, tutte con evento positivo e PAY riuscita, ci si aspetta `scanned = positiveEventsFound = reconciliationCases = recovered = payExecuted = 10` e tutti i contatori di errore/gestione manuale a zero. Ci si aspettano 10 report `RECOVERED` per quella run giornaliera. Nella verifica APD dopo un recupero completo riuscito, controllare gli stati finali attesi di posizione/opzione (ad esempio `PAID` / `PO_PAID`), senza dedurli dagli stati precedenti al recupero presenti nei report. Insiemi di dati diversi possono produrre totali diversi.

### 7.5 Query di consultazione

Utilizzare strumenti Cosmos autorizzati. I parametri devono essere valorizzati con gli identificativi effettivi. Quando sono noti partition key e ID, preferire una point read.

Riepilogo in `gpd-reconciliation-range-runs`, partizione = UUID del range:

```sql
SELECT * FROM c
WHERE c.id = 'summary' AND c.executionId = @rangeExecutionId
```

Checkpoint giornalieri nella stessa partizione:

```sql
SELECT * FROM c
WHERE c.documentType = 'DAY' AND c.executionId = @rangeExecutionId
```

Run giornaliera in `gpd-reconciliation-runs`, partizione = data:

```sql
SELECT * FROM c
WHERE c.day = @day AND c.id = @logicalRunKey
```

Report in `gpd-reconciliation-reports`:

```sql
SELECT * FROM c WHERE c.executionId = @dailyExecutionId
```

La sola selezione per execution ID giornaliero attraversa le partizioni dei report; una query cross-partition consuma più RU rispetto a letture mirate per partizione. Non eliminare manualmente riepiloghi, checkpoint o run giornaliere per ritentare un'operazione: contengono i riferimenti necessari per coerenza e riutilizzo.

## 8. Operatività del worker e diagnosi

Se la GET del range non mostra avanzamento, verificare tramite gli strumenti operativi autorizzati la disponibilità del worker, il relativo Deployment e i log applicativi. Queste informazioni non sono esposte dalle API di riconciliazione.

Correlare i log del worker con l'UUID del range e quelli applicativi con l'execution ID giornaliero / chiave logica. Conservare `X-Request-Id` per la diagnosi delle richieste HTTP.

| Sintomo | Verifiche |
| --- | --- |
| Range fermo in `CREATED` | Repliche/readiness del worker, accesso Cosmos, ambiente corrispondente e configurazione discovery |
| Range `RUNNING` senza avanzamento visibile | Run corrente, log worker, proprietario/scadenza lease e timestamp; può trattarsi anche di worker arrestato in attesa di riavvio |
| `FAILED` | `errorCode`/`errorMessage` della run, `lastError` del range, log applicativi |
| `BLOCKED` | Intenzione di dispatch, esecuzione giornaliera attesa, validazione ETag/snapshot, contatori o timeout di monitoraggio |
| Run giornaliera `DONE`, range bloccato | Contatori di errore tecnico/PAY diversi da zero oppure dati di completamento invalidi |
| Nessun report ma giornata completata | Numero di candidate ed eventi positivi; l'assenza di evento positivo non produce report |
| `404` tramite APIM | Base URL/versione, distribuzione/pubblicazione dell'operazione, poi ID/ambiente richiesti |
| `409` sulla POST del range | Stessa chiave riutilizzata con ambito diverso; conservare il range originale e correggere la richiesta desiderata |

Lo shutdown ordinato del worker rilascia la lease e conserva range/checkpoint; il range può rimanere `RUNNING` senza proprietario. All'avvio successivo il worker può individuare e proseguire gli intervalli incompleti ammessi dalla discovery. Dopo un arresto improvviso può essere necessario attendere la scadenza della lease. Arrestare il worker non interrompe la riconciliazione giornaliera già avviata nel processo API.

In DEV i valori Helm attuali prevedono una replica worker, strategia `Recreate`, discovery ogni `5s` con pagina di `10`, polling giornaliero ogni `5s`, timeout giornaliero `24h`, timeout HTTP di connessione/richiesta `3s`/`15s` e shutdown grace `30s` entro una termination grace del pod di `60s`. In assenza di override, il fallback applicativo del polling giornaliero è `30s`. Verificare la configurazione distribuita anziché presumere questi valori per ogni ambiente.

Ripristinare la disponibilità del worker permette di riprendere il lavoro incompleto individuabile, non i record `FAILED` o `BLOCKED`. Lo stato `PAUSED` è riconosciuto dal modello interno ed escluso dalla discovery; non esistono API di pausa/ripresa.

