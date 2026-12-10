# Setup and configuration

WebDisplay runs on Java 17 and MySQL 8. Flyway creates and updates the schema automatically, so a new installation needs only an empty database, a few environment variables and a first admin account.

## Prerequisites

| Requirement | Notes |
| --- | --- |
| Java 17 | The Maven wrapper (`./mvnw`) downloads Maven itself. |
| MySQL 8 | One database for the application, a separate one for tests. |
| ClamAV | Required for identity-document uploads; uploads are refused when it is not running. |
| Optional | Docker (ELK logging), n8n (customer assistant). |

## 1. Databases

```sql
CREATE DATABASE webdisplay_db;
CREATE DATABASE webdisplay_test;   -- used only by the automated tests
```

## 2. Configuration

Spring Boot reads these from environment variables (or an IntelliJ run configuration). [`.env.example`](../.env.example) shows these variables with their defaults; it is not loaded automatically, so export them or add them to your run configuration.

| Variable | Required | Purpose |
| --- | --- | --- |
| `DB_URL` | Yes | `jdbc:mysql://localhost:3306/webdisplay_db` |
| `DB_USERNAME`, `DB_PASSWORD` | Yes | MySQL account |
| `DOCUMENT_UPLOAD_DIR` | No | Private storage for identity documents (default `~/webdisplay-secure-storage/id-documents`) |
| `CLAMAV_HOST`, `CLAMAV_PORT` | No | ClamAV daemon (default `127.0.0.1:3310`) |
| `SESSION_COOKIE_SECURE` | Production | `true` when served over HTTPS |
| `N8N_AI_WEBHOOK_URL`, `N8N_AI_SHARED_SECRET` | No | Optional customer assistant |

Never commit real values. `.env` files, logs and upload folders are ignored by Git.

## 3. Run

```bash
./mvnw spring-boot:run
```

The application starts on <http://localhost:1111>. Swagger UI (`/swagger-ui.html`) is only enabled in the development profile: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`.

## Create the first admin

A new database has no users. Create one admin with a temporary password; the first sign-in forces a password change.

1. Hash a temporary password (macOS and most Linux systems include `htpasswd`):

   ```bash
   htpasswd -bnBC 12 "" 'Temp-Pass-2026!' | tr -d ':\n'; echo
   ```

2. Insert the admin, pasting the hash:

   ```sql
   INSERT INTO webdisplay_db.users (username, email, password, role, must_change_password)
   VALUES ('admin', 'you@example.com', '<paste the $2y$... hash>', 'ADMIN', 1);
   ```

3. Sign in as `admin`. Staff receive a one-time sign-in code by e-mail when no mobile number is on file; during development the code is printed in the application console. Then choose a new password.

All further staff and customers are created from the dashboards.

## Sign-in codes

| Who | When a code is asked |
| --- | --- |
| Admin, Employee, Bank Manager, Helpdesk | Every sign-in |
| Customer | On a device not yet remembered (customers may remember a device for 90 days) |

Codes go to a valid mobile number, otherwise to the e-mail on file. Development builds print them to the console (`OtpDeliveryService`); connect an SMS and e-mail provider before going live. `app.login-otp.enabled=false` switches the second step off, for example on a test machine.

## ClamAV

```bash
brew install clamav          # macOS
freshclam                    # download virus signatures
clamd                        # start the daemon on port 3310
```

Scanner and quarantine settings: [UPLOAD-SECURITY.md](UPLOAD-SECURITY.md).

## Tests

```bash
DB_URL=jdbc:mysql://localhost:3306/webdisplay_test ./mvnw clean test
```

Tests stop immediately if the database name does not end in `_test`, so they can never touch `webdisplay_db`. Upload tests start their own fake ClamAV.

## Optional components

- **Central logging:** [elk/README.md](../elk/README.md) (Elasticsearch, Logstash, Kibana via Docker Compose).
- **Encrypted backups:** scripts in [`ops/`](../ops/).
- **Customer assistant:** import [`n8n/webdisplay-customer-ai-workflow.json`](../n8n/webdisplay-customer-ai-workflow.json) and set the two `N8N_AI_*` variables.

## Before going live

- [ ] Serve over HTTPS and set `SESSION_COOKIE_SECURE=true`.
- [ ] Connect a real SMS and e-mail provider for one-time codes.
- [ ] Use a dedicated MySQL user with only the privileges the application needs.
- [ ] Keep ClamAV signatures updated (`freshclam` on a schedule).
- [ ] Set `server.servlet.session.timeout` to 10–15 minutes.
