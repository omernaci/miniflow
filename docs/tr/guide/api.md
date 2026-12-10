# HTTP API

Sunucunun ortamında `MINIFLOW_API_TOKEN` değerini ayarlayın. `/api/**` isteklerinde token'ı `Authorization` başlığıyla gönderin.

```bash
curl -H "Authorization: Bearer $MINIFLOW_API_TOKEN" http://localhost:8080/api/workflows
```

Akış editörü açık tarayıcı oturumunu kullanır ve yazma isteklerinde CSRF token'ı gönderir. Webhook'lar varsayılan olarak
herkese açıktır. Webhook isteklerinde de bearer token istemek için `MINIFLOW_WEBHOOK_PUBLIC=false` ayarlayın.
`/workflows` altındaki JSON dışa aktarma bağlantıları açık bir tarayıcı oturumu gerektirir.
Slack onay geri çağrısında kimlik doğrulama için Slack istek imzası kullanılır.

| Metot | Yol | Açıklama |
|---|---|---|
| GET | `/api/workflows` | Tüm akışlar |
| GET / PUT / DELETE | `/api/workflows/{id}` | Oku / oluştur-güncelle / sil |
| POST | `/api/workflows/import?overwrite=true` | Tek akış veya dizi içe aktar |
| POST | `/api/workflows/{id}/run` | Manuel çalıştır; gövde = tetikleyici verisi (pasifken de çalışır) |
| GET | `/api/executions`, `/api/executions/{id}` | Son 50 çalıştırma / tek çalıştırma |
| POST | `/api/executions/{id}/resume` | Bekleyen çalıştırmayı düğümün bir çıktı dalından sürdür |
| GET | `/api/node-types` | Kayıtlı düğüm tipleri |
| GET / POST | `/webhook/{path}` | Webhook tetikleyici (akış aktif olmalı). Son düğümün çıktısıyla `{ executionId, status, data }` döner; bir `respond` düğümü çalıştıysa ve yürütme başarılıysa son `respond` düğümünün yanıtı döner |
| POST | `/api/approvals/slack` | `approval` düğümü için imzalı Slack düğme geri çağrılarını alır |
| GET | `/workflows/{id}/export`, `/workflows/export` | JSON indir |

API hata mesajları seçili dili izler (`miniflow-lang` çerezi veya `?lang=`).

## Bekleyen çalıştırmalar

Duraklatılan çalıştırmanın durumu `WAITING` olur. Kayıt `waiting.id`, `waiting.nodeId` ve zamanlayıcı
varsa `waiting.resumeAt` alanlarını içerir. Çalıştırma durakladığında webhook HTTP 202 ve çalıştırma
kimliğini döndürür. Çalıştırmalar sayfasında Bekliyor durumuna göre filtreleyebilirsiniz.

Mevcut bekleme kimliğini `POST /api/executions/{id}/resume` uç noktasına gönderin. Varsayılan dal
`main` olur. İsteğe bağlı `data` alanları, duraklayan düğümün özgün girdisindeki eşleşen alanların
üzerine yazılır.

```json
{ "waitId": "<waiting.id>", "branch": "approved", "data": { "who": "Ada" } }
```

Yanıtta aynı çalıştırma kimliği döner. Her yeni duraklama için yeni bir bekleme kimliği üretilir.
Bekleme kimliği güncel değilse, çalışma tamamlandıysa veya zamanlayıcının süresi dolduysa uç nokta
HTTP 409 döndürür. MiniFlow kapalıyken süresi dolan zamanlayıcılar yeniden başlatıldığında
yapılandırılmış daldan devam eder.
Slack onay düğümleri doğrulanmış bir Slack kararıyla veya süre dolduğunda devam eder. Genel devam
ettirme uç noktası bu beklemeler için HTTP 409 döndürür.

Düğüm, bir geri çağrı beklemek için `NodeResult.suspend()` ya da zamanlanmış biçimde devam etmek
için `NodeResult.suspendUntil(instant, branch)` döndürebilir. Geri çağrı entegrasyonu
`ctx.executionId()` ve dönen sonucun `waiting().id()` değerini kullanabilir.

MiniFlow, duraklama sırasında kaydedilen akış tanımıyla devam eder. Devam eden çalışma yarıda kesilirse
kaydedilmiş duraklamadan tekrar başlanabilir ve bu bölümdeki düğümler yeniden çalışabilir.
