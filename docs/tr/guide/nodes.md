# Düğüm referansı

| Düğüm | Ne yapar | Ana parametreler | Çıktı |
|---|---|---|---|
| `trigger` | Akışı başlatır | `path`, `cron`, `listen`, `sample`, `signatureSecretVar` | tetikleyici verisi |
| `set` | Alan ekler / değiştirir | `values`, `keepInput` (varsayılan true) | girdi + values |
| `if` | true/false dallanma | `condition` | girdi, dal `true`/`false` |
| `switch` | Değere göre dallanma, her case için bir çıkış | `value`, `cases`, `ignoreCase` (varsayılan false) | girdi, dal = eşleşen case veya `default` |
| `respond` | Webhook HTTP yanıtını belirler | `status` (varsayılan 200), `headers`, `body` (metin → `text/plain`, diğerleri JSON; `Content-Type` verilirse o kullanılır) | `status`, `headers`, `body` |
| `loop` | `item` dalını listedeki her eleman için çalıştırır | `items`, `maxItems` (varsayılan 100) | `done`: `items` (her turun son çıktısı), `count` |
| `aggregate` | Bir listeyi özetler | `items`, `mode` (collect, count, sum, avg, min, max, groupBy, join, unique), `field` (noktalı yol), `separator` | `result`, `count` (groupBy için ayrıca `counts`) |
| `dedupe` | new/seen dallanma | `key` | girdi, dal `new`/`seen` |
| `wait` | Bekler | `seconds` (0–300) | girdi |
| `waitUntil` | Belirtilen zamana kadar veya verilen süre boyunca bekler, yeniden başlatıldığında devam eder | `at`, `plus` | girdi |
| `approval` | Slack’te onay veya ret bekler | `credential`, `text`, `approvers`, `timeoutHours` (varsayılan 24) | girdi + `decision`, `decidedBy`, `decidedAt`; dallar `approved`, `rejected`, `timeout` |
| `http` | HTTP isteği | `method`, `url`, `headers`, `body`, `credential` (http-header), `failOnError`, `pagination` | `status`, `ok`, `body`, sayfalama varsa `items`, `failOnError: false` ile bağlantı hatalarında `error` |
| `log` | Uygulama loguna yazar | `message` | girdi + `logged` |
| `metric` | Prometheus metriği yazar | `metric` (counter, gauge, histogram), `name` (başına `miniflow_` eklenir), `labels`, `value` (counter: varsayılan 1), `buckets` (histogram), `description` | girdi + `metric` (`type`, `name`, `labels`, `value`) |
| `slack` | Kanala mesaj | `credential`, `text` | `sent`, `status` |
| `email` | SMTP ile gönderir | `credential`, `to`, `cc`, `subject`, `text`, `html` (bool), `attachments` | `sent` |
| `database` | SQL çalıştırır | `credential`, `query`, `params`, `maxRows` | SELECT: `rows`, `count`, `first`; diğer: `updated` |
| `spreadsheet` | CSV / XLSX üretir | `rows`, `format` (xlsx/csv), `fileName`, `columns`, `sheetName`, `delimiter` | `file`, `rowCount`, `columns` |
| `file` | Yerel dökümanları listele / oku | `operation` (list/read), `path`, `pattern`, `recursive`, `pages` (PDF), `maxChars` | list: `files`, `count`; read: `text`, `pages`, `chars`, `truncated` |
| `rss` | RSS/Atom okur | `url`, `limit` | `title`, `items`, `latest` |
| `ai` | LLM'e sorar | `credential`, `prompt`, `system`, `maxTokens`, `temperature`, `json` | `text`, `data` (`json:true` ise), `usage` |
| `github` | Issue ve gist işlemleri | `credential`, `operation` (createIssue, comment, addLabels, close, createGist), `repo`, `title`, `body`, `labels`, `issueNumber`; gist: `fileName`, `content`, `description`, `public` | `number`, `url`; gist: `id`, `url`, `rawUrl` |
| `googleSheets` | Satır ekle / oku | `credential`, `operation` (append/read), `spreadsheetId`, `range`, `values`, `columns` | append: `updatedRange`; read: `rows` |
| `redis` | Kuyruk / pub-sub / anahtar | `credential`, `operation` (rpush, lpush, publish, set, get, incr, del), `key`/`channel`, `message`, `ttlSeconds` | işleme göre (`length`, `value`, …) |
| `rabbitmq` | Mesaj yayınlar (onaylı) | `credential`, `exchange`, `routingKey`, `message`, `declareQueue` | `messageId` |
| `kafka` | Mesaj üretir | `credential`, `topic`, `key`, `message` | `partition`, `offset` |

Notlar:
- **SQL:** Değerleri sorguya yapıştırmayın, isimli parametre kullanın: `"query": "… WHERE email = :email", "params": {"email": "{{ input.email }}"}`. Sütun adları küçük harfle gelir (`{{ input.first.order_no }}`). H2, PostgreSQL ve MySQL sürücüleri hazır.
- **Dosyalar:** `spreadsheet` çıktısında `file` (`name`, `mimeType`, `size`, base64 `data`) var. E-postaya ek: `"attachments": "{{ input.file }}"` (veya liste). Türkçe Excel'de CSV için `"delimiter": ";"` önerilir; UTF-8 BOM otomatik eklenir.
- **Yerel dökümanlar:** `file` yalnızca `MINIFLOW_FILES_DIR` ile verilen klasörde çalışır (yollar bu klasöre göredir; `..` ve klasör dışına çıkan linkler reddedilir). `read` PDF, Word `.docx` ve metin dosyalarını (txt, md, csv, json, html, xml, yml, log) okur. `maxChars` değerinden uzun metin kesilir ve `truncated` true olur; uzun PDF'lerde `"pages": "1-5"` ile sayfa aralığı okuyun. Gizli dosyalar `list` sonucunda yer almaz.
- **Gist:** `content` metin veya satır listesi olabilir. Satırlar `.md` için Markdown tablo, `.csv` için CSV, diğerlerinde biçimli JSON olur — yani `"content": "{{ nodes['query'].rows }}"` ve `"fileName": "report.md"` yeterli. `"public": true` verilmedikçe gist gizlidir (gizli gist listelenmez ama özel değildir: bağlantıyı bilen okuyabilir).
- **Yapay zekâ `json: true`:** `system` içinde tam JSON biçimini tarif edin; çözülmüş nesne `data` alanındadır.
- **HTTP ile izleme:** `"failOnError": false` ile 4xx/5xx *ve* bağlantı hataları akışı durdurmaz; `{{ !input.ok }}` ile kontrol edin.
- Hata mesajlarına URL yazılmaz; webhook adresleri ve token'lar geçmişe sızmaz.

## Zamana kadar bekleme

`at` alanı `2027-01-15T09:00:00Z` gibi bir ISO-8601 tarih ve saati alır. Saat dilimi ofseti verilmezse sunucunun saat dilimi kullanılır. Düğümün çalıştığı andan itibaren beklemek için yalnızca `plus` alanını kullanın (`PT2H` veya `P3D` gibi). İki alan da verilirse süre belirtilen zamana eklenir.

```json
{ "type": "waitUntil", "params": { "at": "{{ trigger.createdAt }}", "plus": "P3D" } }
```

Süre hesabında bir gün 24 saattir. Bekleme zamanı geldiyse akış hemen devam eder. Bekleyen yürütmenin durumu `WAITING` olur. Akış, kaydedilen tanım ve ilerleme üzerinden aynı yürütme kimliğiyle devam eder. Bekleme süresi MiniFlow kapalıyken dolarsa yürütme MiniFlow açıldığında devam eder.

## Slack onayları

1. Aynı Slack uygulamasında **Incoming Webhooks** ve **Interactivity** özelliklerini açın. Interactivity Request URL alanına `https://MINIFLOW-ADRESINIZ/api/approvals/slack` girin. Slack bu HTTPS adresine erişebilmelidir. [Slack etkileşim ayarları](https://docs.slack.dev/interactivity/handling-user-interaction/)
2. MiniFlow’da kanalın `webhookUrl` adresini ve Slack uygulamasının **Basic Information** bölümündeki `signingSecret` anahtarını içeren bir Slack kimlik bilgisi oluşturun. Slack üye kimliklerini virgülle ayırarak **Varsayılan onaylayanlar** alanına girin. Düğümdeki `approvers` listesi bu ayarı geçersiz kılar.
3. `approved`, `rejected` ve `timeout` çıkışlarını ilgili adımlara bağlayın.

```json
{ "id": "approve", "type": "approval", "params": { "credential": "slack", "text": "{{ input.amount }} TL iade edilsin mi?", "timeoutHours": 24 } }
```

İlk geçerli karar veya süre sonuna kadar çalıştırma `WAITING` durumundadır. Sunucu yeniden başlatılsa bile kaydedilen akış devam eder. Geçmişte `decision` sonucu, `decidedBy` Slack üye kimliği (süre dolduğunda `null`) ve `decidedAt` UTC zaman damgası görünür.

## HTTP sayfalama

Ardışık yanıtlardaki öğeleri birleştirmek için isteğe bağlı `pagination` nesnesini kullanın.

```json
{
  "url": "https://api.github.com/repos/owner/repo/issues",
  "pagination": {"mode": "link-header", "maxPages": 10, "itemsPath": "body"}
}
```

- `link-header` yanıtın `Link` başlığında `rel="next"` ile belirtilen adresi izler.
- `next-url` her yanıttan sonra `nextUrl` ifadesini değerlendirir. Örneğin `"nextUrl": "{{ response?.body?.nextUrl }}"` kullanılabilir. Sonuç null veya boşsa sayfalama biter.
- `page` ilk istekte `pageParam` ile belirtilen sorgu parametresini (varsayılan `page`) 1 olarak ayarlar ve boş bir sayfa gelene kadar artırır.

`maxPages` varsayılan olarak 10'dur ve ilk isteği de sayar. Her yanıttaki JSON dizisini `itemsPath` ile seçin. Örneğin iç içe bir liste için `body.data.items` kullanılabilir. Varsayılan `body`, doğrudan yanıt gövdesinde dönen diziyi seçer.

Birleştirilen dizi, istek sırasıyla `items` alanında döner. `status`, `ok` ve `body` son yanıtı gösterir. `failOnError: false` ayarında başarısız bir istek sayfalamayı sonlandırır ve o ana kadar toplanan öğeler döner. Sayfalama, ilk URL ile aynı kaynaktaki devam adresleri için ayarlanan başlıkları, kimlik bilgilerini ve istek gövdesini yeniden kullanır.
- **Metrikler:** `metric` düğümü iş metriklerini Prometheus'a aktarır; `/actuator/prometheus` adresinden okunur (dışarı açılan tek actuator uç noktası). `counter` değeri ekler, `gauge` değeri ayarlar, `histogram` bir gözlem kaydeder (`_count`, `_sum`, `_max`; `buckets` verilirse ör. `[10, 50, 100]` ayrıca `_bucket` serileri). Örnek: `{ "id": "count-order", "type": "metric", "params": { "metric": "counter", "name": "orders_total", "labels": { "status": "{{ input.status }}" }, "value": 1 } }` → `miniflow_orders_total{status="paid"}`. Ad ve etiket adlarında yalnızca harf, rakam ve `_` olabilir; bir ad her zaman aynı tür ve etiket adlarıyla kullanılmalı; en fazla 10 etiket, değerler en fazla 200 karakter.
- ⚠️ **Yüksek kardinaliteli etiketler:** etiket değerlerinin her farklı birleşimi bellekte ve Prometheus'ta ayrı bir zaman serisidir. Az sayıda sabit değeri olan etiketler kullanın (`status`, `region`, `channel`) — kullanıcı ID'si, sipariş numarası, e-posta, URL, zaman damgası veya tutar asla kullanmayın (tutarları `value` ile verin). MiniFlow `MINIFLOW_METRIC_MAX_SERIES` (varsayılan 1000) seriden sonra yeni seri oluşturmaz ve düğüm hata verir; mevcut seriler çalışmaya devam eder.
