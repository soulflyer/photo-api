# photo-api


Photo-API provides system and database access for photo processing tasks. Used by the hinh-anh clojurescript app.

## Installation

The published library is available from Clojars:

    [com.github.soulflyer/photo-api "0.2.0"]

The published jar includes the production `config.edn`, `logback.xml`, and
`photo_api.env` namespace, so a consuming launcher can call
`photo-api.core/-main` directly. The jar is a normal dependency jar; it is not
AOT-compiled and is not a standalone executable.

The database is a single SQLite file, normally `~/Pictures/photos.db`.
Create or upgrade it with the `image-lib` migration command:

    cd ~/Code/Clojure/image-lib
    lein run -m image-lib.migrate

## Running

The server is started by running the uberjar with the command:

    java -jar ~/Code/Clojure/photo-api/target/uberjar/photo-api.jar >> /tmp/photo-api.log &

This starts the server on port 31001.

The database path defaults to `~/Pictures/photos.db` and can be overridden with
a command line option, system property or environment variable:

    java -jar target/uberjar/photo-api.jar --database-path /path/to/photos.db

    java -Ddatabase-path="/path/to/photos.db" -jar target/uberjar/photo-api.jar

    DATABASE_PATH="/path/to/photos.db" java -jar target/uberjar/photo-api.jar

### Health check

    curl http://localhost:31001/health
    {"status":"ok"}

The endpoint answers without touching the database, so clients can poll it
while waiting for the server to come up.

If `PHOTO_API_PARENT_PID` is set, the server exits when that process does.
hinh-anh sets it when it spawns the API, so a crashed desktop app cannot leave
the server holding the port. It is unset for manual and REPL use.


### Development
For development use, I switch the client to port 31000 and fire up a clojure repl using M-x cider-jack-in and run (mount/start)

Use a `.direnv` file, ignored by git, that contains an entry like this:
```
export DATABASE_PATH="$HOME/Pictures/photos.db"
```
### Building

For local development tests:

    lein test

To build the standalone executable uberjar (used when running the API directly):

    lein uberjar

This produces `target/uberjar/photo-api.jar`.

Should alter the title in the swagger configuration to make it easy to differentiate the development version from the production version.

### Releasing to Clojars

The Clojars artifact uses the `:production` profile, which adds `env/prod/clj`
and `env/prod/resources`. Test and development dependencies stay out of the
published POM.

Check the artifact before deploying:

    lein with-profile +production jar

That writes `target/production/photo-api-0.2.0.jar`. It should contain
`photo_api/env.clj`, the production `config.edn` and `logback.xml`, and no
`env/dev`, `env/test`, or test files.

Deploy with Clojars credentials (for example via
`~/.lein/credentials.clj.gpg`):

    lein with-profile +production deploy clojars

Clojars versions are immutable; if a published release needs a change, bump
the version. The standalone `lein uberjar` artifact is separate from the
Clojars dependency jar.

## Backup and sync

The database is a single SQLite file, normally `~/Pictures/photos.db`. Do not
copy it while the API is running: committed changes may still be in the
`photos.db-wal` file next to it. Take a consistent snapshot instead:

    mkdir -p ~/Pictures/snapshots
    snapshot="$HOME/Pictures/snapshots/photos-$(date +%Y%m%dT%H%M%S).db"
    sqlite3 ~/Pictures/photos.db "VACUUM INTO '$snapshot'"

`sqlite3 ~/Pictures/photos.db ".backup '$snapshot'"` works too. Sync the
`snapshots` directory to the second machine and the external disk. Keep
`photos.db`, `photos.db-wal`, and `photos.db-shm` out of bidirectional sync.

The away machine is a mostly read-only copy. On return, stop the home API,
replace `~/Pictures/photos.db` with the snapshot from the away machine, and
restart the API. This is a one-way restore, not a merge.

Keep the old MongoDB database read-only as a rollback copy until the SQLite
version has been in use for a while.

### Snapshot CLI

The packaged Hình Ảnh app uses these `photo-api` commands automatically:

    java -jar photo-api.jar snapshot --db ~/Pictures/photos.db \
      --out ~/Documents/org-mode/photos-latest.db \
      --hostname "$(hostname)" --app-version 0.2.0

    java -jar photo-api.jar restore --db ~/Pictures/photos.db \
      --in ~/Documents/org-mode/photos-latest.db

    java -jar photo-api.jar snapshot-info --db ~/Documents/org-mode/photos-latest.db

`snapshot` uses `VACUUM INTO`, checks `PRAGMA integrity_check`, stores snapshot
metadata inside the file, and atomically replaces the target only after all
checks pass. `restore` validates the snapshot, keeps the replaced live
database as `~/Pictures/photos.db.previous`, removes live `-wal`/`-shm`
files, and atomically installs the snapshot. Do not run `restore` while
`photo-api` is using the live database.

`snapshot-info` accepts `--db FILE` for one snapshot or `--dir DIR` for all
`*.db` files in a directory, printing JSON.

## API Details

To see the full API, start the server and view the API docs page on http://localhost:31001/swagger-ui/index.html

Calls that change the database or cause external actions use `PUT`, `POST`,
`PATCH` or `DELETE` with a JSON body. The old `GET` write routes remain as
compatibility aliases until the rebuilt frontend has been verified.

## TODO
Remove the compatibility `GET` write routes once the frontend migration is
verified.

## License

Copyright © 2017 Iain Wood
