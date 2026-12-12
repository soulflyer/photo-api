# photo-api


Photo-API provides system and database access for photo processing tasks. Used by the hinh-anh clojurescript app.

## Installation

The database is a single SQLite file, normally `~/Pictures/photos.db`.
Create or upgrade it with the `image-lib` migration command:

    cd ~/Code/Clojure/image-lib
    lein run -m image-lib.migrate

## Running

The server is started by running the uberjar with the command:

    java -jar ~/Code/Clojure/photo-api/target/uberjar/photo-api.jar >> /tmp/photo-api.log &

This starts the server on port 31001.

The database path defaults to `~/Pictures/photos.db` and can be overridden with
either a system property or an environment variable:

    java -Ddatabase-path="/path/to/photos.db" -jar target/uberjar/photo-api.jar

    DATABASE_PATH="/path/to/photos.db" java -jar target/uberjar/photo-api.jar


### Development
For development use, I switch the client to port 31000 and fire up a clojure repl using M-x cider-jack-in and run (mount/start)

Use a `.direnv` file, ignored by git, that contains an entry like this:
```
export DATABASE_PATH="$HOME/Pictures/photos.db"
```
### Building

    lein uberjar

Should alter the title in the swagger configuration to make it easy to differentiate the development version from the production version.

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

## API Details

To see the full API, start the server and view the API docs page on http://localhost:31001/swagger-ui/index.html

## TODO
All calls to the API are currently implemented using GET. This needs to be switched over to PUT for the calls that actually change the database or cause external actions. Currently there are no actions that would cause a real problem by being repeated, but its not cool.

Also the parameter order is not consistent across all the calls.

## License

Copyright © 2017 Iain Wood
