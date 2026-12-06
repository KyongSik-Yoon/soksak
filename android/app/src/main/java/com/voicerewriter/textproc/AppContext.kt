package com.voicerewriter.textproc

/**
 * Classifies the focused app into a context category (code/terminal, email, chat, ...).
 *
 * Terminals are not automatically code: most dictation into one is a natural-language prompt
 * to an AI agent, so a terminal counts as code only when the text looks like a shell command.
 * Dedicated code editors are always code. The package map is partial/substring-based for
 * robustness across OEM variants.
 */
object AppContext {

    enum class Category(val key: String, val label: String) {
        GENERIC("generic", "Other apps"),
        CODE("code", "Code & terminals"),
        EMAIL("email", "Email & docs"),
        CHAT("chat", "Chat & messaging"),
        SOCIAL("social", "Social"),
        NOTES("notes", "Notes"),
    }

    private val emailHints = listOf(
        "gmail", "com.google.android.gm", "outlook", "office.word", "office.outlook",
        "apps.docs", "yahoo.mobile.client.android.mail", "fastmail", "spark", "notion",
        "superhuman", "proton.android.mail", "protonmail",
    )
    private val chatHints = listOf(
        "whatsapp", "telegram", "org.thoughtcrime.securesms", "messaging", "messenger",
        "facebook.orca", "slack", "discord", "com.google.android.apps.messaging",
        "samsung.android.messaging", "wechat", "viber", "skype", "teams", "google.android.talk",
        "com.kakao.talk", "kakaotalk", "jp.naver.line",
    )
    private val socialHints = listOf(
        "twitter", "com.twitter", "x.android", "reddit", "instagram", "threads", "mastodon",
        "bluesky", "bsky", "linkedin", "snapchat", "tiktok",
    )
    private val notesHints = listOf(
        "keep", "samsung.android.app.notes", "obsidian", "bear", "standardnotes",
        "simplenote", "joplin", "evernote", "onenote",
    )

    /** Category of [text] dictated into [pkg]; code/terminal is decided by content. */
    fun categoryFor(pkg: String?, text: String): Category {
        if (useCodeMode(pkg, text)) return Category.CODE
        val p = pkg?.lowercase() ?: return Category.GENERIC
        return when {
            emailHints.any { p.contains(it) } -> Category.EMAIL
            chatHints.any { p.contains(it) } -> Category.CHAT
            socialHints.any { p.contains(it) } -> Category.SOCIAL
            notesHints.any { p.contains(it) } -> Category.NOTES
            else -> Category.GENERIC
        }
    }

    /**
     * 전사 전 프롬프트 바이어스용 앱 카테고리 판별(텍스트 없이 패키지명만으로 분류).
     * 터미널·IDE·코드 앱은 자연어 프롬프트라도 개발 용어 비중이 높으므로 [Category.CODE]로 분류한다.
     */
    fun categoryForPackage(packageName: String?): Category {
        val p = packageName?.lowercase()?.trim().orEmpty()
        if (p.isEmpty()) return Category.GENERIC
        if (p in codeEditors || p in terminals ||
            terminalHints.any { p.contains(it) } ||
            codePackageHints.any { p.contains(it) }
        ) {
            return Category.CODE
        }
        return when {
            emailHints.any { p.contains(it) } -> Category.EMAIL
            chatHints.any { p.contains(it) } -> Category.CHAT
            socialHints.any { p.contains(it) } -> Category.SOCIAL
            notesHints.any { p.contains(it) } -> Category.NOTES
            else -> Category.GENERIC
        }
    }

    /**
     * 320자 프롬프트 예산 내에서 [packageName] 컨텍스트에 맞는 단어장 항목을 앞순위로 정렬한다.
     * - 터미널·IDE·코드([Category.CODE]): 개발·영문/기호 용어 우선, 연락처 후순위.
     * - 메신저·메일·소셜([Category.CHAT], [Category.EMAIL], [Category.SOCIAL]): 연락처·인명 우선, 기술 기호 용어 후순위.
     * - 일반([Category.GENERIC], [Category.NOTES]): 기본 순위(자동 학습 별칭 > 수동 입력 > 연락처).
     */
    fun prioritizeForContext(entries: List<VocabEntry>, packageName: String?): List<VocabEntry> {
        if (entries.size <= 1) return entries
        return when (categoryForPackage(packageName)) {
            Category.CODE -> entries.sortedWith(
                compareByDescending<VocabEntry> { codePriority(it) }
                    .thenByDescending { it.learnedAliases.isNotEmpty() }
                    .thenBy { it.source != "manual" },
            )
            Category.CHAT, Category.EMAIL, Category.SOCIAL -> entries.sortedWith(
                compareByDescending<VocabEntry> { messagingPriority(it) }
                    .thenByDescending { it.learnedAliases.isNotEmpty() }
                    .thenBy { it.source != "manual" },
            )
            Category.GENERIC, Category.NOTES -> entries.sortedWith(
                compareByDescending<VocabEntry> { it.learnedAliases.isNotEmpty() }
                    .thenBy { it.source != "manual" },
            )
        }
    }

    private fun codePriority(e: VocabEntry): Int {
        if (e.source == "contact") return 0
        val c = e.canonical.trim()
        if (isStrongTechTerm(c)) return 3
        if (c.any { it in 'A'..'Z' || it in 'a'..'z' }) return 2
        return 1
    }

    private fun messagingPriority(e: VocabEntry): Int {
        if (e.source == "contact") return 3
        val c = e.canonical.trim()
        if (isStrongTechTerm(c)) return 1
        return 2
    }

    /** 기호 결합(Next.js, whisper.cpp, C++, CI/CD, k8s-prod), 영문+숫자, CamelCase, 대문자 약어 등 개발 용어 여부. */
    internal fun isStrongTechTerm(canonical: String): Boolean {
        if (canonical.isEmpty()) return false
        if (canonical.any { it in "./_+-#:" }) return true
        val hasLatin = canonical.any { it in 'A'..'Z' || it in 'a'..'z' }
        val hasDigit = canonical.any { it in '0'..'9' }
        if (hasLatin && hasDigit) return true
        val upperCount = canonical.count { it in 'A'..'Z' }
        val lowerCount = canonical.count { it in 'a'..'z' }
        // 대문자 약어(MR, API, NPU) 또는 내부 대문자 CamelCase(GitLab, ClickHouse)
        if (upperCount >= 2 && lowerCount == 0) return true
        if (lowerCount > 0 && canonical.drop(1).any { it in 'A'..'Z' }) return true
        return false
    }

    private val codePackageHints = listOf(
        "vscode", "intellij", "jetbrains", "androidide", "github", "gitlab",
        "termius", "juicessh", "neovim", "codeeditor",
    )

    // Dedicated code editors — content here is overwhelmingly code.
    private val codeEditors = setOf(
        "com.microsoft.vscode", "com.itsaky.androidide", "com.foxdebug.acode",
        "com.spck.editor", "com.rhmsoft.code", "com.sketchware.remod",
        "com.jetbrains.intellij",
    )

    // Terminals — could be commands OR (often) AI prompts; decide by content.
    private val terminals = setOf(
        "com.googlecode.iterm2", "com.apple.terminal", "com.termux", "com.termux.styling",
        "com.server.auditor.ssh.client", "org.connectbot", "dev.warp.warp",
    )

    private val terminalHints = listOf("term", "terminal", "iterm", "tmux", "ssh", "shell", "console")

    // Common command leaders — a strong "this is a shell command" signal.
    private val commandVerbs = setOf(
        "cd", "ls", "pwd", "git", "npm", "npx", "node", "yarn", "pnpm", "python", "python3",
        "pip", "pip3", "brew", "docker", "kubectl", "ssh", "scp", "sudo", "cat", "less",
        "tail", "head", "grep", "rg", "awk", "sed", "curl", "wget", "make", "cargo", "go",
        "rustc", "tmux", "chmod", "chown", "mkdir", "rm", "cp", "mv", "touch", "export",
        "source", "kill", "ps", "top", "vim", "nvim", "nano", "code", "open", "echo",
    )

    /** Whether [text] dictated into [pkg] is code/terminal input rather than prose. */
    private fun useCodeMode(pkg: String?, text: String): Boolean {
        val p = pkg?.lowercase() ?: return false
        if (p in codeEditors) return true
        if (p in terminals || terminalHints.any { p.contains(it) }) return looksLikeCommand(text)
        return false
    }

    private val WHITESPACE_RE = Regex("\\s+")
    private val CLI_FLAG_RE = Regex("\\s-{1,2}[A-Za-z]")

    /** Conservative: commands are short and start with a known verb / flag / path. */
    private fun looksLikeCommand(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val words = t.split(WHITESPACE_RE)
        if (words.size > 10) return false // long => natural-language prompt, not a command
        val first = words[0].lowercase().trim('$', '>', '#')
        if (first in commandVerbs) return true
        if (t.startsWith("/") || t.startsWith("~/") || t.startsWith("./")) return true
        if (CLI_FLAG_RE.containsMatchIn(t)) return true // has a CLI flag
        return false
    }
}
