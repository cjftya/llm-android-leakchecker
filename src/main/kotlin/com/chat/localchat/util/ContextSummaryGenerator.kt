package com.chat.localchat.util

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

class ContextSummaryGenerator {

    /**
     * 입구 함수: 파일 타입에 따라 자바/코틀린 요약 생성
     */
    fun generate(element: PsiElement): String {
        return when (element) {
            is KtClass -> generateKotlinSummary(element)
            is PsiClass -> generateJavaSummary(element)
            else -> "지원하지 않는 대상입니다. (KtClass 또는 PsiClass 필요)"
        }
    }

    // --- [1. Kotlin 대응 로직] ---
    private fun generateKotlinSummary(ktClass: KtClass): String {
        val sb = StringBuilder()
        val ktFile = ktClass.containingKtFile

        sb.append("### [Kotlin Class: ${ktClass.name}]\n")
        // toLightClass()를 통해 자바의 관점에서 상속 계층을 추적 (안드로이드 컴포넌트 확인용)
        sb.append("- Inheritance: ${getInheritanceChain(ktClass.toLightClass())}\n")
        sb.append("- Tech Stack: ${detectKotlinImports(ktFile)}\n\n")

        // 필드(Property) 추출
        sb.append("#### 1. Fields\n")
        val properties = ktClass.getProperties() // 기본 확장 함수가 없을 경우 ktClass.declarations.filterIsInstance<KtProperty>()
        if (properties.isEmpty()) sb.append("- No fields declared.\n")
        properties.forEach { prop ->
            val modifier = prop.modifierList?.text ?: "private"
            val type = prop.typeReference?.text ?: "Unknown"
            sb.append("- $modifier ${if (prop.isVar) "var" else "val"} ${prop.name}: $type\n")
        }

        // 메서드(Function) 추출 - declarations에서 직접 필터링 (가장 확실함)
        sb.append("\n#### 2. Method Signatures\n")
        val functions = ktClass.declarations.filterIsInstance<KtNamedFunction>()
        if (functions.isEmpty()) sb.append("- No methods declared.\n")
        functions.forEach { func ->
            val params = func.valueParameters.joinToString { "${it.name}: ${it.typeReference?.text}" }
            val returnType = func.typeReference?.text?.let { ": $it" } ?: ""
            sb.append("- fun ${func.name}($params)$returnType\n")
        }

        return sb.toString()
    }

    // --- [2. Java 대응 로직] ---
    private fun generateJavaSummary(psiClass: PsiClass): String {
        val sb = StringBuilder()
        val javaFile = psiClass.containingFile as? PsiJavaFile

        sb.append("### [Java Class: ${psiClass.name}]\n")
        sb.append("- Inheritance: ${getInheritanceChain(psiClass)}\n")
        sb.append("- Tech Stack: ${detectJavaImports(javaFile)}\n\n")

        // 필드 추출
        sb.append("#### 1. Fields\n")
        if (psiClass.fields.isEmpty()) sb.append("- No fields declared.\n")
        psiClass.fields.forEach { field ->
            val modifiers = field.modifierList?.text ?: "private"
            sb.append("- $modifiers ${field.type.presentableText} ${field.name};\n")
        }

        // 메서드 추출
        sb.append("\n#### 2. Method Signatures\n")
        if (psiClass.methods.isEmpty()) sb.append("- No methods declared.\n")
        psiClass.methods.forEach { method ->
            val modifiers = method.modifierList.text
            val params = method.parameterList.parameters.joinToString { "${it.type.presentableText} ${it.name}" }
            val returnType = method.returnType?.presentableText ?: "void"
            sb.append("- $modifiers $returnType ${method.name}($params);\n")
        }

        return sb.toString()
    }

    // --- [3. 공통 유틸리티] ---

    private fun getInheritanceChain(psiClass: PsiClass?): String {
        val chain = mutableListOf<String>()
        var current = psiClass
        // java.lang.Object까지 올라가며 모든 부모 클래스 이름 수집
        while (current != null && current.qualifiedName != "java.lang.Object") {
            chain.add(current.name ?: "Unknown")
            current = current.superClass
        }
        return if (chain.isEmpty()) "None" else chain.joinToString(" -> ")
    }

    private fun detectKotlinImports(ktFile: KtFile): String {
        val imports = ktFile.importDirectives.mapNotNull { it.importedFqName?.asString() }
        return summarizeTech(imports)
    }

    private fun detectJavaImports(javaFile: PsiJavaFile?): String {
        val imports = javaFile?.importList?.importStatements?.mapNotNull { it.qualifiedName } ?: emptyList()
        return summarizeTech(imports)
    }

    private fun summarizeTech(imports: List<String>): String {
        val libs = mutableListOf<String>()
        if (imports.any { it.contains("rxjava") }) libs.add("RxJava")
        if (imports.any { it.contains("kotlinx.coroutines") }) libs.add("Coroutines")
        if (imports.any { it.contains("retrofit") }) libs.add("Retrofit")
        if (imports.any { it.contains("dagger") || it.contains("hilt") }) libs.add("DI(Hilt)")
        return if (libs.isEmpty()) "[Standard SDK]" else libs.joinToString(", ", "[", "]")
    }
}