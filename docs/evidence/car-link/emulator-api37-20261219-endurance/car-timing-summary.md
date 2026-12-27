Label: emulator (API 37, userdebug), simulated head unit, in-memory link, test composable (not the real dashboard); says nothing about a real head unit or USB

| Profile | Startup | Kind | Sessions | Failures | VR → first acknowledged picture: median / p95 ms | VR → first working tap: median / p95 ms | max tap ms | Owner's p95 target |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| wide | serial | cold | 30 | 0 | 409 / 531 | 468 / 594 | 817 | < 3000 ms: met |
| wide | serial | warm | 30 | 0 | 138 / 153 | 198 / 211 | 216 | < 1500 ms: met |
| wide | concurrent | cold | 30 | 0 | 321 / 350 | 379 / 410 | 468 | < 3000 ms: met |
| wide | concurrent | warm | 30 | 0 | 122 / 142 | 181 / 205 | 208 | < 1500 ms: met |
| compact | serial | cold | 30 | 0 | 327 / 379 | 385 / 435 | 442 | < 3000 ms: met |
| compact | serial | warm | 30 | 0 | 116 / 152 | 172 / 205 | 255 | < 1500 ms: met |
| compact | concurrent | cold | 30 | 0 | 304 / 373 | 362 / 443 | 445 | < 3000 ms: met |
| compact | concurrent | warm | 30 | 0 | 110 / 134 | 168 / 192 | 198 | < 1500 ms: met |

Cold only, test process start → attach (not included above): median 165 ms, p95 205 ms, max 311 ms.
Sessions 240; failures 0; targets met in 8 of 8 groups.
Encoders: c2.android.avc.encoder 1920x1080@30 6000 kbit/s key 2.0s profile=1 level=4; c2.android.avc.encoder 800x480@30 1111 kbit/s key 2.0s profile=1 level=3.1
