# Additional Permission under GNU AGPLv3 Section 7

This file grants an additional permission under Section 7 of the **GNU Affero General Public License, version 3 (AGPL-3.0)** (see [`LICENSE`](LICENSE)) for **Cardfolio (명함첩)** (`https://github.com/khyum97/Business-card-scanner-app`).

The text of `LICENSE` itself is unmodified.

---

## Linking and Distribution Exception for Google ML Kit & Play Services

> Copyright (C) 2026 khyum97 and Cardfolio contributors
>
> **Additional permission under GNU AGPL version 3 section 7**
>
> If you modify this Program, or any covered work, by linking, combining, compiling, packaging, or distributing it with any of the following Excluded Components (or a modified version of them), containing parts covered by the terms of the applicable third-party agreements for those components, the licensors of this Program grant you additional permission to convey the resulting work as source code or binary/application package (including Android APK/AAB artifacts), without requiring those Excluded Components to be licensed under the GNU AGPL version 3:
>
> 1. **Google ML Kit** libraries and runtime components, including `com.google.mlkit:text-recognition-korean` and its transitive ML Kit dependencies;
> 2. **Google Play Services** client/runtime libraries and system APIs required to operate Google ML Kit; and
> 3. **Android platform SDK libraries and system runtimes** distributed by Google or device manufacturers as part of the Android operating system or toolchain.
>
> **Conditions and Limitations**
>
> - This additional permission applies **only** to the combination, linking, packaging, and conveyance of this Program with the Excluded Components listed above.
> - **All other obligations of the GNU AGPL version 3 remain in full force** for this Program and any modifications to it, including copyleft source-code sharing and Section 13 (remote network interaction) obligations. You may **not** make modifications to this Program itself closed-source or withhold corresponding source code for this Program when conveying binaries or offering modified versions over a network.
> - This file does **not** grant any license or rights to the Excluded Components themselves; users and redistributors remain solely responsible for complying with Google's applicable terms and conditions.
> - Per AGPL-3.0 Section 7, if you modify this Program, you may choose to remove this additional permission from your modified version if you wish (provided you do not infringe others' rights).
> - **Contributions**: Unless explicitly stated otherwise, any contribution submitted for inclusion in this repository is licensed under the GNU AGPL version 3 together with this Section 7 additional permission.

---

## 한국어 요약 안내 (참고용)

*정확한 법적 효력은 위 영문 조항을 기준으로 하며, 아래 내용은 이해를 돕기 위한 요약입니다.*

- **왜 필요한가요?** 본 앱은 자체 소스코드를 **AGPL-3.0**으로 공개하지만, 온디바이스 한글 OCR을 위해 독점 바이너리 SDK인 **Google ML Kit Korean OCR**과 **Google Play Services**를 함께 빌드합니다. 예외 조항이 없으면 제3자가 앱을 빌드·수정해 APK로 재배포할 때 라이선스 충돌 우려가 생깁니다.
- **무엇이 허용되나요?** Google ML Kit, Google Play Services 및 Android 플랫폼 런타임과 본 앱을 결합·빌드·APK/AAB로 배포하는 행위를 AGPL-3.0 Section 7 예외로서 명시적으로 허용합니다.
- **무엇은 여전히 의무인가요?** **본 앱(명함첩) 자체의 소스코드나 수정본은 여전히 AGPL-3.0을 따라야 합니다.** 누군가 이 앱을 수정해 배포하거나 네트워크 서비스로 제공할 경우, 수정된 소스코드를 비공개로 숨기지 않고 동일한 조건으로 공개해야 합니다.
- **기여자 동의:** 본 저장소에 Pull Request 등으로 기여되는 코드도 별도 명시가 없는 한 `AGPL-3.0 + 본 Section 7 예외 조항` 조건으로 제공되는 것으로 봅니다.
