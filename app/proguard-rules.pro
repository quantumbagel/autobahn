# SPDX-License-Identifier: GPL-3.0-or-later
# What R8 can't see for itself. The libraries, Compose, kotlinx.serialization and Android's own parts (the manifest's
# components, AIDL, enums' valueOf) bring their rules along; :windows has those of the companion (consumer-rules.pro).

# Names stay as they are. It costs 0.7 MB, and three things read them: the crash log, which keeps only Autobahn's own frames
# (CrashRecord), the check that no developer class is in a release (tools/release.py), and whoever helps with a report.
-dontobfuscate
# With mapping.txt (docs/RELEASE.md) a line number leads back to the source, also where R8 moved code into another method.
-keepattributes SourceFile,LineNumberTable

# R8 also merges classes that look alike, which gives several one name and one identity. Not these, whose class is asked
# for while Autobahn runs (javaClass, simpleName). The type around them needs the rule as well: without it R8 forgets that
# they are inside, and simpleName says "DrivingDecision$OffTrip" instead of "OffTrip".
# - What went wrong, in the crash log, in reasons people are shown and in the recorder:
-keep,allowshrinking class * extends java.lang.Throwable
# - the driving decision, which the model is told by its name (CarDataTool in AppTools.kt):
-keep,allowshrinking class dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
-keep,allowshrinking class dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision$*
# - what was pressed on Talk, which the recorder writes by its name (AssistantRuntime.talkIntent):
-keep,allowshrinking class dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
-keep,allowshrinking class dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent$*
# - and what a window dropped here would do, compared by its class (Drop.sameAs in Arranger.kt).
-keep,allowshrinking class dev.quantumbagel.autobahn.core.arrange.Outcome$*
