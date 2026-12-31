# Offline timetables

`build_timetable.py` turns the public transport feeds (GTFS) of a region into one compact file, which the phone searches
without a connection. `feeds/` lists the feeds of each region with their licence and the credit the app has to show.

    python3 -I build_timetable.py feeds/es.json --work ~/timetables --out ~/timetables/es.sctt
    # With --offline only the feeds already in the work folder are used. Otherwise missing ones are downloaded.
    ./refresh.sh ~/timetables    # All regions, with new downloads. Do this at least once a month.
    python3 -m unittest test_timetables

`publish.py` packs the results for the update inside the app. A monthly GitHub job (`timetables.yaml`, on the default
branch) runs `refresh.sh`, then puts the files in the release `timetables`. The list goes up last, so an app never sees a
file that isn't there yet.

* Downloads and results stay outside the repository. `-PtimetablesDir=<folder with the .sctt files>` packs them into the
  app; without it the app has no timetables.
* Every feed in `es.json` allows commercial use (checked 2026-12-31). Check that before adding one, and note its own
  licence, not the one of the place it was downloaded from.
* `ma.sctt` is for private use only: the times belong to ONCF and Supratours, who have not said that others may use them.
  Never put it in an app for others.
* A feed without a licence is listed, never included. An expired feed or one that repeats another is left out.
* `key_env` names an environment variable with your own key for a source that needs one. Never write a key in a list.
* A feed counts as valid until fewer than half of its usual trips run, whatever date it claims for itself.
* A stop where one may board only after phoning the operator is not offered for boarding.
* The layout of the file is in `ttformat.py`; `libs/timetable` reads it. Change `VERSION` with the layout.
* Ferries without an open timetable come from OpenStreetMap (`osm_ferries.py`) as crossings without a clock: the app shows
  the ports and the operators, says that the times are not known, and never shows an hour for them.
* Most Spanish files come from the plain file downloads of Transitous, at a gentle pace. Their service for trip searches is
  not used. Each file keeps the licence of its publisher; `no_licence` in the report lists the ones left out.
