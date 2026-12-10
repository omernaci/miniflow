# HTTP API

Sunucunun ortamında `MINIFLOW_API_TOKEN` değerini ayarlayın. `/api/**` isteklerinde token'ı `Authorization` başlığıyla gönderin.

```bash
curl -H "Authorization: Bearer $MINIFLOW_API_TOKEN" http://localhost:8080/api/workflows
```

Akış editörü açık tarayıcı oturumunu kullanır ve yazma isteklerinde CSRF token'ı gönderir. Webhook'lar varsayılan olarak
herkese açıktır. Webhook isteklerinde de bearer token istemek için `MINIFLOW_WEBHOOK_PUBLIC=false` ayarlayın.
`/workflows` altındaki JSON dışa aktarma bağlantıları açık bir tarayıcı oturumu gerektirir.

| Metot | Yol | Açıklama |
|---|---|---|
| GET | `/api/workflows` | Tüm akışlar |
| GET / PUT / DELETE | `/api/workflows/{id}` | Oku / oluştur-güncelle / sil |
| POST | `/api/workflows/import?overwrite=true` | Tek akış veya dizi içe aktar |
| POST | `/api/workflows/{id}/run` | Manuel çalıştır; gövde = tetikleyici verisi (pasifken de çalışır) |
| GET | `/api/executions`, `/api/executions/{id}` | Son 50 çalıştırma / tek çalıştırma |
| GET | `/api/node-types` | Kayıtlı düğüm tipleri |
| GET / POST | `/webhook/{path}` | Webhook tetikleyici (akış aktif olmalı). Son düğümün çıktısıyla `{ executionId, status, data }` döner; bir `respond` düğümü çalıştıysa ve yürütme başarılıysa son `respond` düğümünün yanıtı döner |
| GET | `/workflows/{id}/export`, `/workflows/export` | JSON indir |

API hata mesajları seçili dili izler (`miniflow-lang` çerezi veya `?lang=`).
