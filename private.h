#pragma once

#define OSM_CONSUMER_KEY "zz16eUusTr4TcVhoKQrgOJaRzZAeI2ktbVx6e3yn"
#define OSM_CONSUMER_SECRET "7g4XrlhFkiOG1I3Zpqh8ajo94P9cNNXaU2YCMgL7"
#define OSM_OAUTH2_CLIENT_ID "3iB16A21eY8HvxJpPbdih94Us1Po5NfqoWHaZaaCd50"
#define OSM_OAUTH2_CLIENT_SECRET "AKyf1iUliVQ6CWJWQV7NQcx2T1Icr013k5sb7JSK4eU"
#define OSM_OAUTH2_REDIRECT_URI "om://oauth2/osm/callback"
#define OSM_OAUTH2_SCOPE "read_prefs write_api write_notes"
#define MWM_GEOLOCATION_SERVER ""
#define DIFF_LIST_URL ""
// Our own map files, see tools/python/own_maps. A server is asked for one chunk at a time, so it is listed 3 times.
#ifdef OWN_MAPS
#define METASERVER_URL ""
#define OWN_MAPS_URL "https://github.com/yassenn/organicmaps/releases/download/"
#define DEFAULT_URLS_JSON R"({"servers":[")" OWN_MAPS_URL R"(",")" OWN_MAPS_URL R"(",")" OWN_MAPS_URL R"("]})"
#else
#define METASERVER_URL "https://meta.omaps.app/maps"
#define DEFAULT_URLS_JSON \
  R"({"servers":["https://cdn-nl1.organicmaps.app/","https://cdn-uk1.organicmaps.app/","https://cdn.organicmaps.app/"]})"
#endif
#define DEFAULT_CONNECTION_CHECK_IP "162.55.100.169"  // For now the IP of cdn.organicmaps.app
#define TRAFFIC_DATA_BASE_URL ""
#define USER_BINDING_PKCS12 ""
#define USER_BINDING_PKCS12_PASSWORD ""
#define KAYAK_AFFILIATE_ID "kan_267335"
