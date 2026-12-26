# Bike Launcher

A fork of [Open Headunit](https://github.com/andreknieriem/open-headunit) that turns an old phone on a
motorcycle handlebar into an Android Auto screen. Same licence: GNU AGPL v3.

What this fork adds, all in `app/src/main/java/com/andrerinas/openheadunit/bike/`:

- a menu bar at the bottom of every screen: Home, Map, Music, Calls
- a Home dashboard: next turn, GPS speed, time of arrival, song, night look, screen lock, settings
- a music box above the menu bar on the map
- Map and Calls open Android Auto's own map and phone screens

It installs beside the original app. `bike-debug.keystore` is a throwaway debug key, so each test build
can update the last one. Do not sign a release with it.

The fonts in `app/src/main/assets/bike/` are Khand and Hind, under the SIL Open Font License.
