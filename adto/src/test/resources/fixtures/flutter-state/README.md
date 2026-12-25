# State folders from flutter_adto

The files of the `adto` folder exactly as flutter_adto 1.5.2 (commit 83fbf65) wrote them, so that a
test can start this SDK on them: an app that moves from one AdTo SDK to another keeps its state. Only
the dot at the start of each name is gone, because the build leaves out such files.

Made once, in a test of flutter_adto on a desktop with a made-up customer, by keeping the test's
folder. So `adto_install.json` has no `package_first_install_ts`, and its `referrer_status` is the one
of a desktop. Do not edit them by hand.

| Folder | What happened in it |
|---|---|
| `registered` | A registered install, a link that opened the app, a signed-in customer and three events that were not sent |
| `saved-no` | The same with a customer who then said no |
| `waiting-install` | Two starts whose registration the server answered with 503 |
