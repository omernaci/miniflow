# Kurulum ve çalıştırma

## Gereksinimler
- Java 21 (Maven zorunlu değil; proje Maven Wrapper ile gelir, komutlar `./mvnw` kullanır)
- Tarayıcının internete erişimi (editör Drawflow'u jsDelivr CDN'den yükler)
- İsteğe bağlı: Docker ve Docker Compose (PostgreSQL, izleme ve örnek servisler için)

## Başlatma
```bash
export MINIFLOW_ADMIN_PASSWORD='<güçlü-bir-parola-seçin>'
./mvnw spring-boot:run        # http://localhost:8080
./mvnw test                  # testler (dış servis gerekmez)
```

`admin` kullanıcısıyla giriş yapın. Kullanıcı adını değiştirmek için uygulamayı başlatmadan önce
`MINIFLOW_ADMIN_USERNAME` değerini ayarlayın. Betikler, korumalı webhook'lar ve metrik erişimi için
`MINIFLOW_API_TOKEN` değerine ayrı bir gizli bilgi verin (ör. `openssl rand -hex 32` çıktısı).
JAR, IDE ve Docker ile başlatırken bu ayarları işlem ortamına verin.

İlk açılışta src/main/resources/workflows içindeki MiniFlow izleme akışları (istatistik, hata alarmı, haftalık özet) 
yüklenir; bunlar PostgreSQL ve miniflow-db / slack kimlik bilgilerini ister. Veriler ./data/

## Jar oluşturma
```bash
./mvnw -DskipTests package
java -jar target/miniflow-*.jar
```

## H2 yerine PostgreSQL
```bash
# Önce .env dosyasında MINIFLOW_DB_PASSWORD değerini ayarlayın. MINIFLOW_ENCRYPTION_KEY de ayarlanabilir.
docker compose up -d          # localhost:5432'de PostgreSQL 16
export $(grep -v '^#' .env | xargs)
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```
IntelliJ IDEA'da aktif profili `postgres` yapın ve `.env` içindeki değişkenleri çalıştırma yapılandırmasına ekleyin.
Tablolar otomatik oluşur (`ddl-auto=update`).

MiniFlow ve PostgreSQL'i Docker'da çalıştırmak için `docker compose --profile app up -d --build` komutunu kullanın.

## Prometheus ve Grafana ile izleme

`.env` dosyasında `MINIFLOW_DB_PASSWORD` değerini ayarlayın ve tüm servisleri başlatın.

```bash
docker compose --profile monitoring up
```

- MiniFlow [localhost:8080](http://localhost:8080) adresinde çalışır. Ana makinedeki portu değiştirmek için `MINIFLOW_PORT` değerini ayarlayın.
- Prometheus, MiniFlow'un `/actuator/prometheus` uç noktasından 15 saniyede bir metrik toplar. [localhost:9090/targets](http://localhost:9090/targets) sayfasında `miniflow` hedefinin **UP** olduğunu kontrol edin.
- Grafana'ya `admin` kullanıcısıyla giriş yapın ve [MiniFlow Overview](http://localhost:3000/d/miniflow-overview/miniflow-overview) panosunu açın. İlk açılıştan önce `.env` dosyasında `GRAFANA_ADMIN_PASSWORD` ile bir parola belirleyebilirsiniz. Varsayılan yerel parola `admin`.

Pano, MiniFlow başladığından bu yana her iş akışının toplam çalıştırma sayısını, başarısız çalıştırma sayısını ve tahmini p95 süresini gösterir. Verileri görmek için bir iş akışı çalıştırıp Prometheus'un metrikleri toplamasını bekleyin. Örnek sipariş paneli, Metric düğümünün artırdığı bir sayaç kullanır. Depo kök dizininden örnek akışı içe aktarın ve çalıştırın.

```bash
curl -fsS -X POST http://localhost:8080/api/workflows/import \
  -H 'Content-Type: application/json' --data-binary @examples/workflows/monitoring-orders.json
curl -fsS -X POST http://localhost:8080/api/workflows/monitoring-orders/run \
  -H 'Content-Type: application/json' -d '{"status":"paid"}'
```

MiniFlow, Prometheus ve Grafana yalnızca localhost üzerinden erişilebilir. MiniFlow'u bir ters vekil sunucu arkasında çalıştırırsanız metrik uç noktasını dış erişime kapalı tutun. Servisleri durdurup adlandırılmış birimleri korumak için `docker compose --profile monitoring down` komutunu kullanın.

## Yapılandırma
`src/main/resources/application.properties` dosyasındaki varsayılanları ortam değişkenleriyle değiştirebilirsiniz.
Docker Compose değerleri yerel `.env` dosyanızdan okur.

| Ortam değişkeni | Varsayılan | Anlamı |
|---|---|---|
| `MINIFLOW_PORT` | `8080` | HTTP portu |
| `MINIFLOW_ADMIN_USERNAME` | `admin` | Arayüzdeki tek yönetici hesabının kullanıcı adı |
| `MINIFLOW_ADMIN_PASSWORD` | zorunlu | Arayüz parolası. MiniFlow'un başlaması için boş olmayan bir değer gerekir |
| `MINIFLOW_API_TOKEN` | ayarlanmamış | API istemcileri, korumalı webhook'lar ve Prometheus sorguları için bearer token. Token erişimini etkinleştirmek için ayarlayın |
| `MINIFLOW_WEBHOOK_PUBLIC` | `true` | `/webhook/**` isteklerine anonim erişim verir. `false` olduğunda bearer token gerekir |
| `MINIFLOW_PROMETHEUS_PUBLIC` | `false` | `/actuator/prometheus` adresine anonim erişim vermek için `true` yapın |
| `MINIFLOW_DB_URL` | H2 dosyası `./data/miniflow` (`postgres` profilinde `localhost:5432/miniflow`) | JDBC adresi |
| `MINIFLOW_DB_USERNAME` | `sa` / `miniflow` | Veritabanı kullanıcısı |
| `MINIFLOW_DB_PASSWORD` | H2 için boş, PostgreSQL için **zorunlu** | Veritabanı şifresi |
| `MINIFLOW_ENCRYPTION_KEY` | `./data/encryption.key` içinde üretilir | Kimlik bilgilerini şifreleyen anahtar. Geliştirme dışında mutlaka verin |
| `MINIFLOW_DEFAULT_LOCALE` | `en` | Varsayılan arayüz dili (`en` / `tr`); zamanlanmış çalıştırmalardaki hata mesajları da bu dilde |
| `MINIFLOW_EXECUTION_RETENTION_DAYS` | `14` | Geçmiş kaç gün tutulur (her gece 03:00'te temizlik) |
| `MINIFLOW_SEED_EXAMPLES` | `true` | Boş veritabanına başlangıç akışlarını yükle |
| `MINIFLOW_SEED_LOCATION` | `classpath:workflows/*.json` | Başlangıç akışlarının okunduğu yer (ör. `file:/opt/miniflow/seed/*.json`) |
| `MINIFLOW_FILES_DIR` | — | File node'unun listeleyip okuyabileceği klasör. Boşsa File node kapalıdır |
| `MINIFLOW_H2_CONSOLE` | `false` | Giriş yapmış yönetici için `/h2-console` adresinde H2 konsolunu açar (yalnızca geliştirme) |
| `MINIFLOW_VARS_<AD>` | — | Başlangıç değişkenleri, ör. `MINIFLOW_VARS_GITHUBTOKEN` ([Değişkenler](variables.md)) |

Arayüzü Türkçe açmak için: `MINIFLOW_DEFAULT_LOCALE=tr ./mvnw spring-boot:run` (veya sağ üstten **TR**).

## Örneklerin konuştuğu servisleri yerelde çalıştırmak (isteğe bağlı)
```bash
docker run -d --name redis    -p 6379:6379 redis:8
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:4-management   # arayüz: localhost:15672 guest/guest
docker run -d --name kafka    -p 9092:9092 apache/kafka:4.1.0
```
Gerçek posta kutusu olmadan e-posta denemek için [Mailpit](https://github.com/axllent/mailpit):
`docker run -d -p 1025:1025 -p 8025:8025 axllent/mailpit` → SMTP `localhost:1025` (starttls `false`), gelen kutusu `localhost:8025`.
