# FinPilot in Docker

Runs the web app, Spring Boot, the Python service and PostgreSQL together at <http://localhost:8080>.

## First time

1. Stop Spring Boot in your IDE, because it also uses port 8080. Start Docker Desktop.
2. In this folder:

   ```sh
   ./setup.sh                      # creates .env from application-local.properties
   docker compose up -d --wait db  # starts the empty database
   ./copy-data.sh                  # copies your current data (skip for an empty start)
   docker compose up -d --build    # builds and starts everything
   ```

3. Open <http://localhost:8080> and sign in with Google.

Your own PostgreSQL is only read. From then on the two databases are separate: what you change in Docker does not appear in pgAdmin on port 5432.

## Every day

| Task | Command |
| --- | --- |
| Start | `docker compose up -d` |
| Update after code changes | `docker compose up -d --build` |
| Stop, keeping data | `docker compose down` |
| Logs | `docker compose logs -f backend` |
| Back up | `docker compose exec -T db pg_dump -U postgres finAIAgent > finpilot-backup.sql` |

`docker compose down -v` **deletes the Docker database**. Use it only to start again with `copy-data.sh`.

## On your phone, or for friends

Phones need an https address. [ONLINE.md](ONLINE.md) shows how to get one, free from your Mac or on a server.
