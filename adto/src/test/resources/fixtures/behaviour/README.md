# Behaviour cases

`behaviour-cases.json` is a copy, byte for byte, of `test/behaviour/behaviour-cases.json` in
[flutter_adto](https://github.com/ad-to/flutter_adto) at commit
`e759b7f98e99a9d1a14b127af2002c4a010f872a`. The README beside it there explains the format.
Never edit the copy: change the cases there, copy the file and write the new commit here.

`BehaviourCasesTest` runs the cases. The ones that wait for a part that is not built are listed
in it by name, and the test fails when one of them passes.

One thing this runner adds: the cases have saved settings that do not say whose they are. This SDK
takes only settings of its own key and server, so the runner writes those into the file.
