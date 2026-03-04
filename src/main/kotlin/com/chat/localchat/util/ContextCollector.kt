package com.chat.localchat.util

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import kotlinx.coroutines.*
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.psi.KtClass
import java.util.function.Consumer

class ContextCollector(val model: String) {

    private val MAX_FOLLOW_UP_DEPTH = 2

    private val isDeepScan = model.contains("12b")
    private val summaryGenerator = ContextSummaryGenerator()
    private var chunkOutputListener: Consumer<String>? = null
    private val investigatedTargets = mutableSetOf<String>()

    // SupervisorJob을 사용하여 개별 수사 작업 실패가 스코프 전체를 죽이지 않도록 설정
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // PSI 엘리먼트를 안전하게 보관하기 위한 스마트 포인터
    private var smartPointer: SmartPsiElementPointer<PsiElement>? = null

    fun init(chunkCallback: Consumer<String>) {
        chunkOutputListener = chunkCallback
    }

    fun dispose() {
        scope.cancel()
        smartPointer = null
    }

    fun execute(element: PsiElement) {
        if (!element.isValid) return
        // 스마트 포인터 생성
        smartPointer = SmartPointerManager.getInstance(element.project).createSmartPsiElementPointer(element)
        executePhase1()
    }

    private fun postChunk(chunk: String) {
        ApplicationManager.getApplication().invokeLater {
            chunkOutputListener?.accept(chunk)
        }
    }

    private fun executePhase1() {
        val element = smartPointer?.element ?: return
        postChunk("\n🔍 구조를 분석 해보겠습니다...\n")

        // 요약본 생성만 ReadAction에서 수행
        val summary = ReadAction.compute<String, Throwable> { summaryGenerator.generate(element) }

        scope.launch {
            val fullResponse = StringBuilder()
            try {
                OllamaManager.request(
                    model = model,
                    systemPrompt = PromptValues.getPhase1SystemPrompt(isDeepScan),
                    userPrompt = "분석할 클래스 요약본:\n$summary",
                    useJson = true,
                    onChunkReceive = { chunk ->
                        fullResponse.append(chunk)
                        postChunk(".")
                    }
                )

                val jsonResult = robustExtractJson(fullResponse.toString())
                val rootObject = JsonParser.parseString(jsonResult).asJsonObject

                val thought = rootObject.get("thought")?.asString ?: ""
                postChunk("\n\n🕵️ 제 생각은...\n $thought\n")

                val suspects = rootObject.getAsJsonArray("suspects")
                if (suspects == null || suspects.size() == 0) {
                    postChunk("\n✅ 특이사항이 발견되지 않았습니다...\n")
                    return@launch
                }

                withContext(Dispatchers.Default) {
                    executePhase2(suspects)
                }
            } catch (e: Exception) {
                postChunk("\n⚠️ 분석에 실패하였습니다... ${e.message}\n")
            }
        }
    }

    private suspend fun executePhase2(
        suspects: JsonArray,
        currentDepth: Int = 1,
        accumulatedEvidence: StringBuilder = StringBuilder("### [Phase 2: Collected Evidence Summary]\n")
    ) {
        val element = withContext(Dispatchers.Main) { smartPointer?.element } ?: return
        val project = element.project

        if (currentDepth == 1) {
            investigatedTargets.clear()
            postChunk("\n📂 분석된 구조 기반으로 필요한 데이터를 수집하겠습니다...\n")
        }

        val filteredSuspects = suspects.filter {
            val name = it.asJsonObject.get("name").asString
            !investigatedTargets.contains(name)
        }

        // 더 이상 새로 수사할 게 없다면 바로 판결로!
        if (filteredSuspects.isEmpty() && currentDepth > 1) {
            executePhase3(accumulatedEvidence.toString())
            return
        }

        // 1. 현재 지목된 용의자들에 대해 PSI 채증 수행 (ReadAction 내에서 실행)
        filteredSuspects.forEach { suspectElement ->
            val suspect = suspectElement.asJsonObject
            val name = suspect.get("name").asString
            val type = suspect.get("request_type").asString
            val reason = suspect.get("reason").asString

            investigatedTargets.add(name)
            postChunk("📍 해당 데이터를 분석 해보겠습니다... $name\n")

            val code = ReadAction.compute<String, Throwable> {
                val psiClass = getPsiClass(element) ?: return@compute "Class not found"
                when (type) {
                    "METHOD_BODY" -> fetchMethodBody(psiClass, name)
                    "FIELD_USAGES" -> fetchFieldUsages(psiClass, name, project)
                    "CLASS_SUMMARY" -> fetchExternalClassSummary(name, project)
                    else -> "Unknown request type"
                }
            }

            val deepScanLimit = when (currentDepth) {
                1 -> 12000
                2 -> 8000
                else -> 5000
            }
            val limit = if (isDeepScan) deepScanLimit else 5000
            val truncatedCode = if (code.length > limit) {
                // 앞부분 40%(선언/초기화), 뒷부분 60%(해제 로직) 비율로 수집
                val headLimit = (limit * 0.4).toInt()
                val tailLimit = (limit * 0.6).toInt()

                val head = code.take(headLimit)
                val tail = code.takeLast(tailLimit)

                "$head\n\n...[중간 생략: 비즈니스 로직 및 UI 설정]...\n\n$tail"
            } else {
                code
            }

            accumulatedEvidence.append("\n--- Target: $name ($type) [Depth: $currentDepth] ---\n")
            accumulatedEvidence.append("Reason: $reason\n$truncatedCode\n")
        }

        // 2. 12B 모델이고 깊이 제한 내에 있다면 추가 수사 여부 결정
        if (isDeepScan && currentDepth <= MAX_FOLLOW_UP_DEPTH) {
            postChunk("\n🕵️ 추가 데이터가 필요할지 검토해보겠습니다...\n")

            val decision = checkFollowUpRequired(accumulatedEvidence.toString())

            // 상태가 NEED_MORE이고 새로운 용의자가 있는 경우에만 재귀 호출
            if (decision != null &&
                decision.get("status")?.asString == "NEED_MORE" &&
                decision.has("new_suspects") &&
                decision.getAsJsonArray("new_suspects").size() > 0
            ) {
                val nextSuspects = decision.getAsJsonArray("new_suspects")
                // AI가 준 다음 용의자들 중 '진짜 생소한' 녀석들만 골라내기
                val validNextStep = JsonArray()
                nextSuspects.forEach {
                    if (!investigatedTargets.contains(it.asJsonObject.get("name").asString)) {
                        validNextStep.add(it)
                    }
                }

                if (validNextStep.size() > 0) {
                    val thought = decision.get("thought")?.asString ?: ""
                    if (thought.isNotEmpty()) {
                        postChunk("\n추가 데이터에 대한 제 의견은...\n$thought\n\n이에 따라")
                    }
                    postChunk("\n🔍 추가 데이터가 필요하여 수집을 다시 시작하곘습니다...\n")
                    postChunk("\n...\n")
                    executePhase2(validNextStep, currentDepth + 1, accumulatedEvidence)
                    return
                } else {
                    postChunk("\n필요 없을 것 같습니다...\n")
                }
            } else {
                postChunk("\n필요 없을 것 같습니다...\n")
            }
        }

        // 3. 더 이상 파볼 곳이 없거나 최대 깊이에 도달하면 최종 판결(Phase 3)로 이동
        executePhase3(accumulatedEvidence.toString())
    }

    private suspend fun checkFollowUpRequired(currentEvidence: String): JsonObject? {
        // 응답 완료 대기를 위한 Deferred
        val deferred = CompletableDeferred<String>()
        return try {
            // 비동기 호출
            OllamaManager.request(
                model = model,
                systemPrompt = "You are a lead forensic engineer. Think step-by-step. Response must be JSON.",
                userPrompt = PromptValues.getFollowUpPrompt(currentEvidence),
                useJson = true,
                onChunkReceive = { postChunk(".") },
                onComplete = { result -> deferred.complete(result) }
            )

            // 응답이 올 때까지 최대 120초 대기
            val finalResult = withTimeoutOrNull(120000) { deferred.await() } ?: return null

            val json = robustExtractJson(finalResult)
            val root = JsonParser.parseString(json).asJsonObject

            // 데이터 보정 (status가 소문자로 올 경우 대비)
            if (root.has("status")) {
                root.addProperty("status", root.get("status").asString.uppercase())
            }

            root
        } catch (e: Exception) {
            postChunk("⚠️ Follow-up 판단 실패했습니다... ${e.message}")
            null // 에러 시 추가 수사 없이 종료
        }
    }

    private fun executePhase3(evidenceBundle: String) {
        postChunk("\n⚖️ 분석 레포트를 작성 중 입니다...\n")

        scope.launch {
            val finalReport = StringBuilder()
            try {
                OllamaManager.request(
                    model = model,
                    systemPrompt = PromptValues.getPhase3SystemPrompt(isDeepScan),
                    userPrompt = "수집된 증거:\n$evidenceBundle\n최종 판결을 내려줘.",
                    useJson = true,
                    onChunkReceive = { chunk ->
                        finalReport.append(chunk)
                        postChunk(".")
                    }
                )

                val jsonReport = robustExtractJson(finalReport.toString())
                val report = JsonParser.parseString(jsonReport).asJsonObject
                val isLeak = report.get("is_leak").asBoolean
                val severity = report.get("severity")?.asString ?: "UNKNOWN"
                val summary = report.get("summary")?.asString ?: ""
                val description = report.get("description")?.asString ?: ""
                val fixCode = report.get("fix_code")?.asString ?: ""
                val advice = report.get("advice")?.asString ?: ""
                // 1. 타이틀 및 상태
                val statusIcon = if (isLeak) "🚨" else "✅"
                postChunk("\n\n$statusIcon **[분석 종료] ${if (isLeak) "메모리 릭 탐지되었습니다" else "안전합니다"}**")
                postChunk("\n------------------------------------------")

                // 2. 요약 및 위험도 (릭일 때만 강조)
                if (isLeak) {
                    postChunk("\n📌 **요약**: $summary")
                    postChunk("\n🔥 **위험도**: $severity")
                }

                // 3. 상세 이유 (Description)
                postChunk("\n\n📖 **상세 수사 기록**")
                postChunk("\n$description")

                // 4. 수정 코드 (Fix Code) - 릭일 때만 출력하거나, 개선안으로 출력
                if (fixCode.isNotBlank()) {
                    postChunk("\n\n🛠️ **Leaker 제안**")
                    postChunk("\n```\n$fixCode\n```")
                }

                // 5. 마지막 조언
                postChunk("\n\n💡 **조언**")
                postChunk("\n$advice")
                postChunk("\n------------------------------------------")
            } catch (e: Exception) {
                postChunk("\n\n⚠️ 분석 레포트를 작성 중 실패했습니다... ${e.message}")
            }
        }
    }

    // --- [보조 유틸리티] ---

    private fun getPsiClass(element: PsiElement): PsiClass? {
        return when (element) {
            is KtClass -> element.toLightClass()
            is PsiClass -> element
            else -> null
        }
    }

    private fun robustExtractJson(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val start = cleaned.indexOf("{")
        val end = cleaned.lastIndexOf("}")
        return if (start != -1 && end != -1) cleaned.substring(start, end + 1) else cleaned
    }

    // --- [채집 도구 함수들 (ReadAction 내에서 실행됨을 전제)] ---

    private fun fetchMethodBody(psiClass: PsiClass, methodName: String): String {
        val method = psiClass.findMethodsByName(methodName, false).firstOrNull()
        return method?.text ?: "Method '$methodName' not found."
    }

    private fun fetchFieldUsages(psiClass: PsiClass, fieldName: String, project: Project): String {
        val field = psiClass.findFieldByName(fieldName, false) ?: return "Field '$fieldName' not found."
        val containingFile = psiClass.containingFile ?: return "File not found."

        val usagesList = mutableListOf<String>()
        val doc = PsiDocumentManager.getInstance(project).getDocument(containingFile)

        // 1. 검색 쿼리 생성
        val query = ReferencesSearch.search(field, GlobalSearchScope.fileScope(containingFile))

        // 2. 수사 체급에 따른 리밋 설정
        val maxUsages = if (isDeepScan) 10 else 5 // 12B는 더 많은 사용처를 보고 판단할 능력이 있음
        val charLimit = if (isDeepScan) 1000 else 400

        val iterator = query.iterator()
        while (iterator.hasNext() && usagesList.size < maxUsages) {
            val usage = iterator.next()
            val offset = usage.element.textOffset
            val lineNum = doc?.getLineNumber(offset)?.plus(1) ?: "?"

            // 부모 요소의 전체 텍스트 추출 (보통 문장 단위)
            val parent = usage.element.parent
            val rawContext = parent.text.trim()

            // 모델 체급별 문맥 최적화
            val cleanContext = if (isDeepScan) {
                // 12B: 구조적 분석을 위해 줄바꿈을 어느 정도 유지하되, 과도한 공백만 정리
                rawContext.split("\n").joinToString("\n") { it.trimEnd() }
            } else {
                // 4B: 빠른 패턴 매칭을 위해 한 줄로 압축
                rawContext.replace(Regex("\\s+"), " ")
            }

            // 글자 수 제한 적용
            val finalContext = if (cleanContext.length > charLimit) {
                cleanContext.take(charLimit) + "..."
            } else {
                cleanContext
            }

            usagesList.add("[Line $lineNum] $finalContext")
        }

        return if (usagesList.isEmpty()) "No usages found." else usagesList.joinToString("\n")
    }

    private fun fetchExternalClassSummary(className: String, project: Project): String {
        val scope = GlobalSearchScope.projectScope(project)
        val vFiles = FilenameIndex.getVirtualFilesByName("$className.kt", scope)
            .plus(FilenameIndex.getVirtualFilesByName("$className.java", scope))

        val vFile = vFiles.firstOrNull() ?: return "File not found."
        val psiFile = PsiManager.getInstance(project).findFile(vFile) ?: return "Cannot read file."
        val targetClass = PsiTreeUtil.findChildOfAnyType(psiFile, KtClass::class.java, PsiClass::class.java)

        return if (targetClass != null) summaryGenerator.generate(targetClass) else "Class not found."
    }
}