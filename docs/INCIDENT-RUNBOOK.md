# WebDisplay – Incident Runbook

What to do when an attack happens: **Detect → Contain → Recover → Resume → Review.**
Everything below is in the **Admin dashboard → Incident Response** tab unless it says otherwise.

## Recovery targets
| Target | Value | Depends on |
|---|---|---|
| Data loss at most (RPO) | 1 hour | `ops/backup.sh` running hourly from cron |
| Back to normal within (RTO) | 1 hour | backup key available, steps below followed |

For less data loss in production, also turn on MySQL binary logs (point-in-time recovery).

## 1. Detect
- A red/yellow banner on the admin dashboard shows open alerts (refreshed every 30 s).
- Every alert is also written to the log as `SECURITY_ALERT ...` (can be forwarded to e-mail/SMS by a log monitor).
- Open the alert: it shows the count, the busiest IPs and usernames, and a suggested action.

## 2. Contain – pick the matching action
| Alert | Do this |
|---|---|
| Spike in failed sign-ins / many usernames locked | Emergency Mode → **Strict sign-in**; block the busiest IPs |
| Many wrong transfer codes | **Pause transfers to new recipients**; sign out the affected users |
| Many refused transfers | Check Risk Review; if money is at risk → **One-time code for every transfer** or **Pause ALL transfers** |
| Several "This wasn't me" reports | **Pause transfers to new recipients** + **One-time code for every transfer**; consider **Sign out everyone** |
| Dangerous uploads | Block the uploader's account and IP; check Upload Security |
| Rate-limit refusals | Block the busiest IPs |
| No recent complete backup | Run `ops/backup.sh` now and check cron; if documents are missing, see the backup's `.manifest` |

- **A specific account is compromised:** Block account (signs it out at once) → Bank Manager freezes its transfers if needed.
- **Unsure how far it goes:** Sign out everyone (you stay signed in). Customers simply sign in again.
- Signing in, viewing accounts and statements, the Security Center, "This wasn't me", Helpdesk and staff work keep working in every Emergency Mode setting.

## 3. Recover (only if data was damaged or deleted)
1. Stop the WebDisplay app.
2. List backups: `ops/restore.sh --list`
3. Check the chosen backup (nothing live is touched):
   `ops/restore.sh webdisplay-YYYYMMDD-HHMMSS-auto.sql.gz.enc`
   It verifies the file checksums, restores into a scratch database and compares every
   table with the backup's manifest: row count, column definitions, and a SHA-256 hash
   of the table's full contents (every row and column). Only table names and hashes are
   ever printed or stored, never customer data. It then unpacks the documents into a
   staging folder and counts them (the document archive itself is protected by its
   checksum and by encryption, which detects any change).
4. Restore it: `ops/restore.sh <same file> --apply` and type `RESTORE`.
   - A safety backup of the current (damaged) data is taken first (`...-before-restore-<time>`).
   - The database is replaced and compared again, table by table; if anything fails it
     is put back from the safety backup automatically (and that is checked the same way),
     and the documents are not touched.
   - The documents folder is swapped in last (two renames); if that fails the old folder
     is put back and the database rolled back too.
   - If the old folder can NOT be put back, the script says so in lines starting `!!!`,
     prints where your documents are (`id-documents.before-restore-<time>`) and where
     the backup's copy is (`id-documents.restore-staging-<time>`, kept in that case), and
     the exact `mv` commands to recover by hand. Do those before starting the app.
   - If the database rollback itself fails, it says `DATABASE ROLLBACK FAILED` and gives
     the command to restore the safety backup.
   - The old documents folder is kept as `id-documents.before-restore-<time>`.
5. Start the app.

To practise without risk, use a copy of the data and
`RESTORE_SIMULATE_FAILURE=db`, `=swap` or `=swap-putback` with `--apply`.

## 4. Resume
- Sign in as each role and open the dashboard; a customer can view balances and statements.
- Emergency Mode → **Back to normal (all off)**.
- Unblock accounts/IPs only after confirming the person's identity.
- Acknowledge the alerts with a note of what was done.

## 5. Review (within a day)
- Audit History: filter by `EMERGENCY_MODE_CHANGED`, `USER_BLOCKED`, `IP_BLOCKED`, `SESSIONS_REVOKED*`, `SECURITY_ALERT_ACKNOWLEDGED`.
- Write down what happened, how it was noticed, how long each step took, and what to change.

## Set-up (once)
1. `cp ops/backup.env.example ops/backup.env` and fill in the database login and folders
   (`DB_NAME=webdisplay_db`, `DOCUMENTS_DIR` = your `app.document.upload-dir`).
   A backup fails on purpose if the database refers to documents and that folder is missing.
2. Run `ops/backup.sh` once. It creates the **backup key** (`~/.webdisplay/backup.key`).
3. Schedule it hourly: `crontab -e` →
   `7 * * * * /path/to/webdisplay/ops/backup.sh >> ~/webdisplay-backups/backup.log 2>&1`
4. **Keep safe copies of both keys, away from the backups** (password manager or USB):
   - `~/.webdisplay/backup.key` – needed to read backups.
   - `~/webdisplay-secure-storage/keys/document.key` – needed to read customer documents.
   Without these keys the backups and documents cannot be recovered.
   Neither key is ever replaced automatically: if a key goes missing while backups or
   encrypted documents exist (or cannot be checked), the backup / app start stops and
   asks you to put the original key back.
5. Practise once: `ops/restore.sh <latest backup>` (check only) and confirm it says CHECK PASSED.

Needs: `mysql`, `mysqldump`, `gzip`, `tar` and Java 17+ on the PATH.
