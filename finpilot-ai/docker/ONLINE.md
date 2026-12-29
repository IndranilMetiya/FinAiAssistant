# FinPilot online

Phones need an https address. There are two ways to get one, and you can start with A and move to B later.

| | A. From your Mac | B. On a server |
| --- | --- | --- |
| Cost | Free | Monthly server and yearly domain |
| Works when | Your Mac is awake with Docker running | Always |
| Address | `https://your-mac.your-network.ts.net` | Your own domain |

Either way the address is public. Anyone can open the sign-in page, and each person sees only their own data after signing in.

## A. From your Mac

1. Install Tailscale from the Mac App Store and sign in.
2. In `docker/.env`, add this line, then run `docker compose up -d --build` in this folder:

   ```sh
   COOKIE_SECURE=true
   ```

3. Turn on the public address. The first time, Tailscale shows a link where you allow it:

   ```sh
   /Applications/Tailscale.app/Contents/MacOS/Tailscale funnel --bg 8080
   ```

   It prints your address. It can take a few minutes to work everywhere.
4. Continue with [After you have an address](#after-you-have-an-address).

To take FinPilot offline again: `/Applications/Tailscale.app/Contents/MacOS/Tailscale funnel reset`

## B. On a server

You need a Linux server with 4 GB of memory (Ubuntu, for example) and a domain. Point the domain's A record at the server, and open ports 80 and 443 only, plus SSH for yourself.

1. Install Docker on the server: <https://docs.docker.com/engine/install/>
2. On the server, get the code:

   ```sh
   git clone <your repository address> FinAiAssistant
   ```

3. On your Mac, in this folder, stop changes, save your data and copy it over with the settings:

   ```sh
   docker compose stop web backend
   docker compose exec -T db pg_dump -U postgres -Fc finAIAgent > finpilot.dump
   scp .env finpilot.dump user@your-server:FinAiAssistant/finpilot-ai/docker/
   ```

   `.env` must be the same file. With a new encryption key, saved Gmail access and profiles cannot be read.
4. On the server, in `finpilot-ai/docker`, add these lines to `.env`:

   ```sh
   DOMAIN=your-domain.com
   COMPOSE_FILE=docker-compose.yml:docker-compose.server.yml
   NIGHTLY_SYNC=true
   ```

5. Start it:

   ```sh
   docker compose up -d --wait db
   ./restore.sh finpilot.dump
   docker compose up -d --build
   ```

6. Check that your transactions are there, then delete both copies of `finpilot.dump`. Your Mac's Docker database is unchanged, but the two are now separate.

To update later: `git pull`, then `docker compose up -d --build`.

A backup is saved in `docker/backups` every day and kept for 14 days. Copy one to another computer now and then, because these are lost if the server is lost. To use one, start with an empty database and run `./restore.sh backups/<file>`.

## After you have an address

1. Check it. This also prints the redirect address for step 2:

   ```sh
   ./check.sh https://your-address
   ```

2. In [Google Cloud](https://console.cloud.google.com/auth/clients), open your web client and add that redirect address. Keep the localhost one.
3. Under Audience, add your friends as test users, or publish the app so that anyone can sign in. The privacy page is `https://your-address/privacy.html`.
4. Phones:
   - iPhone app: [finpilot-ios/README.md](../finpilot-ios/README.md)
   - Android app: set `finpilot.server` in `finpilot-android/gradle.properties`
   - Without an app: open the address in Safari, then Share > Add to Home Screen
