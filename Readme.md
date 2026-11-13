# LLM Android Leak Checker

Ollama와 로컬 Gemma 3 모델을 이용해 Android 소스 코드의 메모리 누수 가능성을 검토하는 Android Studio 플러그인이에요. Java/Kotlin 클래스의 구조를 요약하고, 의심 지점의 코드를 수집한 뒤 한국어 분석 결과와 수정안을 보여줘요.

Android Studio에 표시되는 플러그인 이름은 **LocalChat**, 도구 창 이름은 **LeakChat**이에요.

> 소스 코드와 LLM 추론을 이용하는 검토 도구예요. 앱 실행이나 힙 덤프 분석으로 실제 누수를 확인하지는 않아요. 결과와 수정 코드는 직접 검토하고 런타임 측정으로 확인해 주세요.

## 주요 기능

- 현재 에디터의 Java/Kotlin 클래스 하나를 선택해 분석해요.
- IntelliJ PSI로 상속 관계, 필드, 메서드 시그니처와 사용 기술을 요약해요.
- 모델이 요청한 메서드 본문, 필드 사용처, 프로젝트 내 관련 클래스 요약을 수집해요.
- 정적 참조, 생명주기와 맞지 않는 참조, 리스너 해제 누락, 내부 클래스의 외부 참조 등을 검토해요.
- 분석 과정과 결과를 LeakChat 창에 표시해요. 결과에는 누수 가능성, 설명, 수정 코드와 조언이 포함될 수 있어요.
- 분석 요청은 `http://localhost:11434/api/generate`의 Ollama 서버로 보내요. 외부 LLM API 키는 사용하지 않아요.

## 준비 사항

| 항목 | 현재 프로젝트 기준 |
| --- | --- |
| 빌드 JDK | 21 |
| 빌드 대상 IDE | Android Studio `2024.2.1.11` |
| Gradle | Wrapper에 설정된 `9.0.0` |
| 모델 실행 환경 | 로컬 Ollama 서버, 기본 포트 `11434` |
| 플러그인에서 선택하는 모델 이름 | `gemma3-4b`, `gemma3-12b` |

플러그인 호환성 설정은 `sinceBuild = 241`이며 상한은 지정하지 않았어요. 모든 Android Studio 버전에서의 동작을 보장하는 의미는 아니에요.

## 1. Ollama와 모델 준비

1. [Ollama](https://ollama.com/)를 설치해 주세요.
2. [Hugging Face](https://huggingface.co/) 등에서 Ollama로 가져올 수 있는 Gemma 3 GGUF 모델을 준비해 주세요.
   - 4B 예시: `gemma-3-4b-it-Q4_K_M.gguf`
   - 12B 예시: `gemma-3-12b-it-Q4_K_M.gguf`
3. 사용할 GGUF 파일과 같은 폴더에 `Modelfile`이라는 텍스트 파일을 만들어요.

4B 모델을 등록하는 예시예요.

```text
FROM ./gemma-3-4b-it-Q4_K_M.gguf
```

해당 폴더에서 아래 명령을 실행해 주세요.

```sh
ollama create gemma3-4b -f Modelfile
```

12B 모델도 사용하려면 `Modelfile`의 내용을 아래처럼 바꿔요.

```text
FROM ./gemma-3-12b-it-Q4_K_M.gguf
```

이어서 12B 모델을 등록해 주세요.

```sh
ollama create gemma3-12b -f Modelfile
```

**등록 이름은 플러그인의 모델 선택 목록과 정확히 같아야 해요.** 두 모델을 모두 준비할 필요는 없고, 사용할 모델만 등록하면 돼요.

Windows에서는 Ollama 앱을 실행하고, Linux 등에서 서버를 직접 시작할 때는 아래 명령을 사용해요. 이미 서버가 실행 중이면 다시 실행할 필요는 없어요.

```sh
ollama serve
```

다른 터미널에서 등록된 모델을 확인해 주세요.

```sh
ollama list
```

## 2. 플러그인 빌드와 설치

JDK 21을 사용하는 환경에서 저장소를 내려받아요.

```sh
git clone https://github.com/cjftya/llm-android-leakchecker.git
cd llm-android-leakchecker
```

Linux / macOS:

```sh
bash ./gradlew buildPlugin
```

Windows PowerShell:

```powershell
.\gradlew.bat buildPlugin
```

빌드된 플러그인 ZIP은 `build/distributions/`에 생성돼요. 처음 빌드할 때는 Gradle, 대상 IDE와 의존성을 다운로드하므로 인터넷 연결이 필요해요.

1. Android Studio의 **Settings → Plugins**를 열어요.
2. 톱니바퀴 메뉴에서 **Install Plugin from Disk…**를 선택해요.
3. `build/distributions/`의 ZIP 파일을 선택해요.
4. IDE에서 요청하면 재시작해 주세요.

## 3. 클래스 분석

1. Android 프로젝트를 열고 인덱싱이 끝날 때까지 기다려요.
2. 분석할 `.java` 또는 `.kt` 파일을 에디터에 열어요.
3. **View → Tool Windows → LeakChat**에서 분석 창을 열어요.
4. 등록해 둔 모델인 `gemma3-4b` 또는 `gemma3-12b`를 선택해요.
5. 입력창을 비워 두고 에디터 커서를 클래스 내부에 놓거나, 입력창에 현재 파일의 클래스 단순 이름을 입력해요. 예: `MainActivity`
6. **분석 실행** 버튼이나 입력창의 **Enter** 키로 시작해요. **Shift+Enter**는 줄바꿈이에요.
7. 분석 과정과 결과를 읽고, 제안된 수정안을 검토해 주세요. 소스 코드에 자동 적용되지는 않아요.

클래스 이름 입력은 **현재 열린 파일 안에서만** 검색해요. 전체 프로젝트 검색이나 패키지를 포함한 클래스 이름 입력은 지원하지 않아요.

## 분석 흐름과 모델 차이

분석은 **클래스 구조 요약 → 의심 지점 선정 → 관련 코드 수집 → 최종 결과 작성** 순서로 진행돼요. 처음에 의심 지점이 없다고 응답하면 최종 보고서 단계 없이 종료돼요.

| 항목 | `gemma3-4b` | `gemma3-12b` |
| --- | --- | --- |
| 프롬프트의 검토 방향 | 대표적인 누수 패턴 중심 | 생명주기와 참조 사슬까지 확장 |
| 최초 의심 지점 요청 | 최대 2개 | 최대 7개 |
| 필드 사용처 수집 상한 | 5개 | 10개 |
| 사용처별 코드 길이 상한 | 400자 | 1,000자 |
| 추가 증거 수집 | 없음 | 필요 시 최대 2회 추가 |
| Ollama 컨텍스트 설정 (`num_ctx`) | 24,576 | 32,768 |

의심 지점 개수는 모델에 전달하는 지침이에요. 응답이 항상 지침을 따르는 것은 아니며, 모델 크기와 컨텍스트 설정에 따라 메모리 사용량과 분석 시간이 달라져요.

## 분석 범위와 한계

- 필드 사용처는 해당 클래스가 들어 있는 **파일 내부**에서만 수집해요.
- 관련 클래스 요약은 프로젝트 안에서 클래스 이름과 같은 이름의 `.java` / `.kt` 파일을 찾아 수집해요. 외부 라이브러리 전체를 분석하지는 않아요.
- 긴 코드와 사용처는 길이 제한으로 일부 생략돼요. 오버로드된 메서드는 첫 번째 검색 결과만 수집해요.
- Kotlin은 PSI 요약과 Java light class 변환을 함께 사용하므로 코드 형태에 따라 수집 정보가 불완전할 수 있어요.
- LLM의 오탐·미탐이나 잘못된 수정 제안이 있을 수 있어요. 결과의 '안전합니다' 표시는 누수가 없다는 보증이 아니에요.

## 문제 해결

| 증상 | 확인할 내용 |
| --- | --- |
| Ollama 서버 오류 또는 응답 없음 | Ollama 실행 여부, `localhost:11434` 접근 여부와 모델 실행에 필요한 메모리를 확인해 주세요. |
| 모델을 찾지 못함 | `ollama list`에 선택한 `gemma3-4b` / `gemma3-12b`가 등록되어 있는지 확인해 주세요. |
| 열려 있는 에디터 파일을 찾지 못함 | 분석할 Java/Kotlin 파일을 에디터에서 선택해 주세요. |
| 클래스를 찾지 못함 | 현재 파일의 클래스 단순 이름을 입력하거나, 입력창을 비우고 커서를 클래스 내부로 옮겨 주세요. |
| JSON 파싱 또는 보고서 작성 실패 | 모델이 예상 형식을 지키지 않았을 수 있어요. 재시도하거나 다른 모델을 선택해 주세요. |
| 빌드 실패 | JDK 21 사용 여부와 Gradle·IDE 의존성 다운로드 가능 여부를 확인해 주세요. |

## 코드 구성

아래 Kotlin 파일은 `src/main/kotlin/com/chat/localchat/` 아래에 있어요.

| 파일 | 역할 |
| --- | --- |
| `MyToolWindow.kt` | LeakChat UI와 분석 대상 선택 |
| `util/ContextSummaryGenerator.kt` | Java/Kotlin 클래스 구조 요약 |
| `util/ContextCollector.kt` | 분석 단계 제어와 PSI 기반 코드 수집 |
| `util/OllamaManager.kt` | Ollama HTTP 요청과 스트리밍 응답 처리 |
| `util/PromptValues.kt` | 모델별 분석 프롬프트 |

플러그인과 도구 창 등록은 `src/main/resources/META-INF/plugin.xml`에서 관리해요.

모델 목록을 바꾸려면 `MyToolWindow.kt`, 서버 주소나 추론 옵션을 바꾸려면 `OllamaManager.kt`를 수정해 주세요. 현재 UI에서는 이 값을 설정할 수 없어요.
