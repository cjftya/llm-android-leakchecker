package com.chat.localchat

import com.chat.localchat.util.ContextCollector
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.DelicateCoroutinesApi
import org.jetbrains.kotlin.psi.KtClass
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.text.DefaultCaret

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
        private val responseArea = JBTextArea("분석할 준비가 되었습니다...").apply {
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
            val classNameInput = inputField.text.trim()
            val model = modelSelector.selectedItem as String

            // 1. UI 상태 초기화: 에디터 및 현재 파일 확보
            val editor: Editor? = FileEditorManager.getInstance(project).selectedTextEditor
            val psiFile = editor?.let { PsiDocumentManager.getInstance(project).getPsiFile(it.document) }

            if (psiFile == null) {
                responseArea.text = "❌ 열려있는 에디터 파일을 찾을 수 없습니다..."
                return
            }

            // 2. 분석 대상(PSI) 찾기
            // 입력창이 비어있으면 커서 위치의 클래스, 입력되어 있으면 해당 이름의 클래스 검색
            val targetElement: PsiElement? = if (classNameInput.isEmpty()) {
                val elementAtCaret = psiFile.findElementAt(editor.caretModel.offset)
                PsiTreeUtil.getParentOfType(elementAtCaret, KtClass::class.java, PsiClass::class.java)
            } else {
                // 파일 내에서 해당 이름의 클래스 찾기
                PsiTreeUtil.findChildrenOfAnyType(psiFile, KtClass::class.java, PsiClass::class.java)
                    .find { it.name == classNameInput }
            }

            if (targetElement == null) {
                responseArea.text = "❌ '${classNameInput.ifEmpty { "현재 위치" }}'에서 클래스를 찾을 수 없습니다..."
                return
            }

            // 3. UI 활성화/비활성화 제어
            responseArea.text = "🕵️ 분석을 시작합니다... (모델: $model)\n"
            inputField.isEnabled = false
            progressBar.isVisible = true

            // responseArea의 스크롤을 항상 아래로 유지하도록 설정
            val caret = responseArea.caret as DefaultCaret
            caret.updatePolicy = DefaultCaret.ALWAYS_UPDATE

            // 4. ContextCollector 인스턴스 생성 및 실행
            val contextCollector = ContextCollector(model)

            contextCollector.init { chunk ->
                // AI로부터 온 조각(Chunk)을 UI에 실시간 추가
                responseArea.append(chunk)

                // 분석 종료 문구가 포함되어 있으면 UI 복구
                if (chunk.contains("분석 종료") || chunk.contains("분석을 종료합니다") ||
                    chunk.contains("실패")) {
                    ApplicationManager.getApplication().invokeLater {
                        inputField.isEnabled = true
                        progressBar.isVisible = false
                        contextCollector.dispose() // 리소스 해제
                    }
                }
            }

            // 5. 실제 수사 실행
            try {
                contextCollector.execute(targetElement)
            } catch (e: Exception) {
                responseArea.append("\n❌ 시스템 에러가 발생하였습니다... ${e.message}")
                inputField.isEnabled = true
                progressBar.isVisible = false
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
    }
}