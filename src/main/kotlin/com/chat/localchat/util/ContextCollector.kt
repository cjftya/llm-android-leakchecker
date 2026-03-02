package com.chat.localchat.util

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiField
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.psi.util.InheritanceUtil

class ContextCollector(private val isDeepScan: Boolean) {

    fun extractMainCode(psiClass: PsiClass): String = runReadAction {
        val summary = buildInheritanceSummary(psiClass)

        if (!isDeepScan) {
            return@runReadAction "// [MODE: LEAN / OPTIMIZED]\n$summary"
        } else {
            val rawText = psiClass.containingFile.text
            val cleanedCode = cleanCodeForAi(rawText)
            return@runReadAction """
                // [MODE: DEEP / FULL-SCAN]
                $summary
                
                --- REFINED SOURCE CODE ---
                $cleanedCode
            """.trimIndent()
        }
    }

    /**
     * [성능 최적화 적용] 상속 계층 제한 및 작업 취소 체크 추가
     */
    private fun buildInheritanceSummary(psiClass: PsiClass): String {
        val sb = StringBuilder("### 🚨 프로젝트 코드 집중 분석 (Framework 제외) ###\n")

        // 1. 프로젝트 내부 클래스들만 계층적으로 수집 (최대 깊이 제한 적용)
        val projectHierarchy = mutableListOf<PsiClass>()
        var current: PsiClass? = psiClass
        var level = 0
        val maxLevel = if (isDeepScan) 5 else 2

        while (current != null && level < maxLevel && isProjectClass(current)) {
            ProgressManager.checkCanceled() // 작업 취소 대응
            projectHierarchy.add(current)
            current = current.superClass
            level++
        }

        // 분석된 계층 출력 (예: BaseActivity -> MyActivity)
        sb.append("1. 분석 범위: ").append(projectHierarchy.reversed().joinToString(" -> ") { it.name ?: "Unknown" })
        if (current != null && !isProjectClass(current)) {
            sb.append(" (상위 ${current.name} 부터는 Framework 영역으로 분석 제외)")
        }
        sb.append("\n")

        // 2. 수집된 프로젝트 계층 내에서만 위험 필드 추출 (allFields 대신 순회)
        sb.append("2. 감시 필드: ")
        val projectFields = projectHierarchy.flatMap { it.fields.toList() }
            .filter {
                ProgressManager.checkCanceled()
                isSuspiciousField(it)
            }

        val displayLimit = if (isDeepScan) 20 else 10
        projectFields.distinctBy { it.name }.take(displayLimit).forEach {
            sb.append("[!]${it.name}(in ${it.containingClass?.name}), ")
        }
        if (projectFields.isEmpty()) sb.append("없음")

        // 3. 프로젝트 계층 내에서만 주요 메서드 추출 (allMethods 대신 순회)
        sb.append("\n3. 탐지 메서드: ")
        // 수정 제안
        val targetMethods = listOf(
            "onCreate", "onStart", "onResume",
            "onPause", "onStop", "onDestroy",
            "onDestroyView", "onCleared"
        )
        val projectMethods = projectHierarchy.flatMap { psiClass ->
            psiClass.methods.filter { method ->
                targetMethods.contains(method.name)
            }
        }
        projectMethods.forEach { method ->
            val className = method.containingClass?.name ?: "Unknown"
            val bodyLimit = if (isDeepScan) 2000 else 800
            val body = method.body?.text?.take(bodyLimit) ?: "{ // 구현부 없음 (super만 호출했을 가능성 높음) }"

            sb.append("\n### [Method Implementation: $className.${method.name}()] ###\n")
            sb.append("```kotlin\n")
            sb.append("override fun ${method.name}() $body\n")
            sb.append("```\n")
        }

        // 4. 자식 클래스 (Deep Scan 전용)
        if (isDeepScan) {
            val childrenCount = ClassInheritorsSearch.search(psiClass).findAll().size
            if (childrenCount > 0) sb.append("\n4. 자식 클래스: ${childrenCount}개 감지")
        }

        return sb.toString()
    }

    /**
     * [성능 최적화 적용] 연관 관계 분석 루프 내 작업 취소 체크
     */
    fun extractRelatedContext(psiClass: PsiClass): String = runReadAction {
        val sb = StringBuilder("\n### 🔗 연관 객체 정밀 분석 ###\n")

        psiClass.allFields.distinctBy { it.name }.forEach { field ->
            // [중요] 필드가 많을 경우 UI 프리징 방지
            ProgressManager.checkCanceled()

            val refClass = (field.type as? PsiClassType)?.resolve()
            if (refClass != null && isProjectClass(refClass)) {
                val tag = if (isCloseableType(refClass)) "[⚠️ Closeable]" else "[일반]"
                sb.append("- ${refClass.name} (from ${field.containingClass?.name}) $tag\n")

                if (isDeepScan) {
                    refClass.allMethods.forEach { method ->
                        ProgressManager.checkCanceled()
                        if (isCleanupMethod(method.name)) {
                            sb.append("  > 해제 후보: ${method.name}()\n")
                        }
                    }
                }
            }
        }
        sb.toString()
    }

    private fun isSuspiciousField(field: PsiField): Boolean {
        val type = field.type.presentableText
        val dangerousKeywords =
            listOf("Context", "View", "Binding", "Disposable", "Job", "Handler", "Thread", "LiveData")
        return field.hasModifierProperty(PsiModifier.STATIC) || dangerousKeywords.any { type.contains(it, true) }
    }

    private fun cleanCodeForAi(text: String): String {
        return text.lines()
            .filter { line ->
                val trimmed = line.trim()
                !trimmed.startsWith("import ") && !trimmed.startsWith("package ") && trimmed.isNotEmpty()
            }
            .joinToString("\n")
            .take(30000)
    }

    private fun isCloseableType(cls: PsiClass) =
        InheritanceUtil.isInheritor(cls, "java.io.Closeable") || InheritanceUtil.isInheritor(
            cls,
            "java.lang.AutoCloseable"
        )

    private fun isCleanupMethod(name: String) =
        listOf("close", "release", "unregister", "dispose", "cancel", "recycle", "remove", "clear", "stop").any {
            name.contains(it, ignoreCase = true)
        }

    private fun isProjectClass(cls: PsiClass): Boolean {
        val vFile = cls.containingFile?.originalFile?.virtualFile
            ?: cls.containingFile?.virtualFile
            ?: return false
        val index = ProjectFileIndex.getInstance(cls.project)
        return index.isInSourceContent(vFile)
    }
}