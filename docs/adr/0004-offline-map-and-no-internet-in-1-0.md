# Offline map, and no internet permission in version 1.0

The map of photo locations will use map files stored on the device: a coarse world map in the app and detailed regions to download from our own server in Germany. A map server would learn from every request which places a user's photos show. The map comes after version 1.0, so that the first version needs no internet permission at all.

## Considered Options

- **OpenStreetMap's public tile server**: its usage policy forbids offline use and bulk downloads.
- **basemap.world, run by German authorities**: worldwide and little work, but the server sees the IP address and the map section.

## Consequences

The internet permission will be added only for downloading regions. We have to host the files ourselves and show the OpenStreetMap attribution.
