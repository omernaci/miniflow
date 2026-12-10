# Üretimde çalıştırma

Kontrol listesi:
- [ ] **Kimlik doğrulama.** `MINIFLOW_ADMIN_PASSWORD` değerini bir gizli bilgi deposundan verin ve HTTPS'yi MiniFlow'da veya ters vekil sunucuda sonlandırın. API istemcileri ve korumalı entegrasyonlar için `MINIFLOW_API_TOKEN` ayarlayın.
- [ ] `MINIFLOW_ENCRYPTION_KEY` değerini bir gizli bilgi deposundan verin ve yedekleyin.
- [ ] PostgreSQL kullanın ve H2 konsolunu kapalı tutun (`MINIFLOW_H2_CONSOLE=false`, varsayılan).
- [ ] İmza destekleyen açık webhook'larda (GitHub) `signatureSecretVar` kullanın; diğerlerinde yola/sorguya gizli bir token koyup `if` ile kontrol edin.
- [ ] Akışların kullandığı veritabanı kullanıcıları en az yetkiye sahip olsun (raporlar için salt okunur).
- [ ] Tek örnek çalıştırın: cron ve kuyruk dinleyiciler uygulama içinde çalışır (birden çok örnek zamanlamaları iki kez çalıştırır).
- [ ] Webhook'lar senkron çalışır — yavaş işleri kuyruğa alın (bkz. export-request/worker).
- [ ] Kontrollü şema değişikliği için `ddl-auto=update` yerine Flyway/Liquibase kullanın.
- [ ] `/actuator/prometheus` adresindeki metrikleri (JVM, HTTP ve `metric` düğümü) bearer token ile okuyun. `metric` düğümlerinde yüksek kardinaliteli etiketlerden kaçının.
- [ ] Logları (`log` düğümleri için `miniflow.log-node`) ve Çalıştırmalar sayfasını izleyin.

## Metrikler

MiniFlow, Prometheus metriklerini `/actuator/prometheus` adresinde sunar. Prometheus'a API token'ını
`authorization.credentials_file` ayarıyla verin. Güvenilir bir ağda anonim erişim için `MINIFLOW_PROMETHEUS_PUBLIC=true` ayarlayın.
MiniFlow, Prometheus metriklerini `/actuator/prometheus` adresinde sunar (uç noktalar `MINIFLOW_ACTUATOR_ENDPOINTS` ile ayarlanır, varsayılan `health,prometheus`):
MiniFlow, Prometheus metriklerini `/actuator/prometheus` adresinde sunar:

| Metrik | Tür | Etiketler |
|---|---|---|
| `miniflow_executions_total` | sayaç | `workflow`, `status` (`success`/`error`), `mode` (`manual`, `webhook`, `schedule`, `queue`, …) |
| `miniflow_execution_duration_seconds` | histogram | `workflow`, `status`, `mode` |
| `miniflow_queue_listener_status` | gösterge (1 = dinliyor, 0 = hata) | `workflow`, `type` (`rabbitmq`/`kafka`/`redis`) |

`/actuator` uç noktasını herkese açmayın; ters vekil sunucuda erişimi kısıtlayın.
