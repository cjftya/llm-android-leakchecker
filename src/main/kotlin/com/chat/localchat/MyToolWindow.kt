package com.chat.localchat

import com.chat.localchat.util.ContextCollector
import com.chat.localchat.util.OllamaManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.psi.*
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar

class MyToolWindowFactory : ToolWindowFactory {

    override fun shouldBeAvailable(project: Project) = true

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val myToolWindow = MyToolWindow(project)
        val content = ContentFactory.getInstance().createContent(
            myToolWindow.getContent(), "LeakChat", false
        )
        toolWindow.contentManager.addContent(content)
    }

    class MyToolWindow(private val project: Project) {
        private val responseArea = JBTextArea("안드로이드 자바 릭 보안관 출동 준비 완료!").apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
        }

        private val inputField = JBTextArea(3, 20).apply {
            lineWrap = true
            wrapStyleWord = true
            emptyText.text = "분석할 class 하나 입력"
        }

        private val progressBar = JProgressBar().apply {
            isVisible = false
            isIndeterminate = true // 릭 분석처럼 진행률을 알 수 없는 작업에 최적
            // IntelliJ 스타일을 위해 경계선을 없애거나 높이를 조절할 수 있습니다.
            putClientProperty("ProgressBar.flatDesign", true)
        }

        private val modelSelector = ComboBox(arrayOf("gemma3-4b", "gemma3-12b"))

        private val content = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            val northPanel = JPanel(BorderLayout()).apply {
                val topRow = JPanel(BorderLayout()).apply {
                    add(JLabel(" [분석 모델 선택] "), BorderLayout.WEST)
                    add(modelSelector, BorderLayout.CENTER)
                }
                add(topRow, BorderLayout.NORTH)
                add(progressBar, BorderLayout.SOUTH) // 모델 선택창 바로 아래에 배치
            }
            add(northPanel, BorderLayout.NORTH)
            add(JBScrollPane(responseArea), BorderLayout.CENTER)

            val southPanel = JPanel(BorderLayout()).apply {
                add(JBScrollPane(inputField).apply { preferredSize = Dimension(0, 100) }, BorderLayout.CENTER)
                val btn = JButton("분석 실행").apply {
                    addActionListener { startAnalysis() }
                }
                add(btn, BorderLayout.EAST)
            }
            add(southPanel, BorderLayout.SOUTH)
            setupInputKeyListener()
        }

        @OptIn(DelicateCoroutinesApi::class)
        private fun startAnalysis() {
            val request = inputField.text.trim()
            val model = modelSelector.selectedItem as String
            val isDeepScan = model.contains("12b")

            val editor = FileEditorManager.getInstance(project).selectedTextEditor
            val currentFile = editor?.let { PsiDocumentManager.getInstance(project).getPsiFile(it.document) }

            responseArea.text = ""
            inputField.isEnabled = false

            GlobalScope.launch(Dispatchers.Main) {
                val targetClass = findTargetClass(request, currentFile)
                if (targetClass == null) {
                    responseArea.append("⚠️ 대상을 찾지 못했습니다. 클래스 이름을 쓰거나 파일을 열어주세요.")
                    inputField.isEnabled = true
                    return@launch
                }

                progressBar.isVisible = true
                responseArea.append("🕵️ [${targetClass.name}] 분석 중... (Model: $model)\n")

                val collector = ContextCollector(isDeepScan)
                val mainCode = collector.extractMainCode(targetClass)
                val relatedContext = collector.extractRelatedContext(targetClass)

                val projectLanguage = runReadAction { targetClass.language.displayName }
                val prompt = buildImprovedPrompt(mainCode, relatedContext, projectLanguage)
//                responseArea.append(prompt)

                OllamaManager.request(model, prompt) { chunk ->
                    ApplicationManager.getApplication().invokeLater {
                        responseArea.append(chunk)
                        responseArea.caretPosition = responseArea.document.length
                    }
                }
                progressBar.isVisible = false
                inputField.isEnabled = true
            }
        }

        private fun findTargetClass(request: String, currentFile: PsiFile?): PsiClass? = runReadAction {
            // [1] 검색 범위를 '내 프로젝트 소스 코드'로 한정합니다.
            val scope = com.intellij.psi.search.GlobalSearchScope.projectScope(project)
            val className = Regex("([A-Z][a-zA-Z0-9.]+)").find(request)?.value ?: return@runReadAction null

            // [2] 풀 경로(FQCN)로 찾기
            if (className.contains(".")) {
                return@runReadAction JavaPsiFacade.getInstance(project).findClass(className, scope)
            }

            // [3] 이름만으로 찾기
            val classes = PsiShortNamesCache.getInstance(project).getClassesByName(className, scope)
            return@runReadAction when {
                classes.isEmpty() -> null
                classes.size == 1 -> classes[0]
                else -> {
                    val currentPkg = (currentFile as? PsiClassOwner)?.packageName
                    classes.find { it.qualifiedName?.startsWith(currentPkg ?: "") == true } ?: classes[0]
                }
            }
        }

        private fun setupInputKeyListener() {
            inputField.addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) {
                    if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) {
                        e.consume()
                        startAnalysis()
                    }
                }
            })
        }

        fun getContent() = content

        private fun buildImprovedPrompt(mainCode: String, relatedContext: String, lang: String): String {
            return """
# [SYSTEM INSTRUCTION]
당신은 Android 메모리 성능 전문가입니다. 제공된 [$lang] 소스 코드와 연관 맥락 데이터를 바탕으로 **가비지 컬렉션(GC)을 방해하는 참조 사슬**을 정밀 분석하십시오.

## [수사 핵심 지침: 리스너 및 비동기 작업]
1. **등록/해제 쌍(Pair) 검증**: 다음의 라이프사이클 쌍이 적절히 지켜졌는지 확인하십시오.
   - `onCreate` ↔ `onDestroy`
   - `onStart` ↔ `onStop`
   - `onResume` ↔ `onPause`
   - `onViewCreated` ↔ `onDestroyView` (Fragment 전용)
2. **비동기 작업 추적**: Coroutine의 `Job/Scope`, RxJava의 `Disposable`, `Timer`, `Thread`가 컴포넌트 소멸 시점에 `cancel()` 또는 `dispose()` 되었는지 '코드 바디'를 통해 증명하십시오.
3. **내부 클래스 경계**: 비정적 내부 클래스(Java)나 `inner class`(Kotlin)가 외부 Activity/Fragment를 참조한 채로 비동기 콜백에 전달되는지 확인하십시오.

## [분석 로직 (Chain of Thought)]
1. **구현 방식 식별**: XML(ViewBinding/findViewById) 또는 Compose 여부를 먼저 파악하십시오.
2. **수명 주기 대조**: UI 컴포넌트보다 오래 사는 객체(Singleton, Global Scope, Static)가 UI 참조를 유출시키는지 확인하십시오.
3. **무죄 추정**: 외부 유출 경로가 없고 수명이 일치하는 일반 필드는 `null` 처리가 없어도 릭으로 판정하지 마십시오.

# [ANALYSIS TARGET DATA]
---
### 📄 1. Source Analysis (Main Class)
$mainCode

---
### 🔗 2. Context & Dependencies (Related Fields)
$relatedContext
---

# [OUTPUT FORMAT - STRICT]
1. [🚨 Leak Risk Score]: (0-100 점수)
2. [Identified Leak Points]: (필드명/리스너명 / 위치 / 구현 방식)
3. [Detailed Reasoning]: 
   - **참조 경로**: GC Root로부터 시작되는 예상 참조 사슬(Reference Chain) 기술.
   - **논리적 근거**: 등록/해제 쌍 누락, 내부 클래스 참조, 혹은 비동기 작업 유출 근거 제시.
4. [Best Solution]: (구조적 해결책 및 아키텍처 조언)
5. [Simple Refactored Code]: (실제 수정된 [$lang] 코드 블록. 불필요한 null 처리 제외)

---
수사를 시작합니다. 반드시 [$lang] 언어의 특성을 고려하여 한국어로 답변하십시오:
[🚨 Leak Risk Score]: 
""".trimIndent()
        }
    }
}