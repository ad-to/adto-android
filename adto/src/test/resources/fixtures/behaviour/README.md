# Behaviour cases

`behaviour-cases.json` is a copy, byte for byte, of `test/behaviour/behaviour-cases.json` in
[flutter_adto](https://github.com/ad-to/flutter_adto) at commit
`671aebbc11822029cc80893a516ea9a4b12c1989`. The README beside it there explains the format.
Never edit the copy: change the cases there, copy the file and write the new commit here.

`BehaviourCasesTest` runs every case for Android.

One thing this runner adds: the cases have saved settings that do not say whose they are. This SDK
takes only settings of its own key and server, so the runner writes those into the file.
