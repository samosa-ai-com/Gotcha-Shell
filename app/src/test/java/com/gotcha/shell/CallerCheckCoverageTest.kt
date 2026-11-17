package com.gotcha.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every method of the Binder interface must call enforceCaller() before
 * anything else. The methods come from the generated interface, so a method
 * added to the AIDL is covered without touching this test; the check reads
 * ShellService.kt because the service needs Android to run.
 */
class CallerCheckCoverageTest {
    private val source = File("src/main/java/com/gotcha/shell/ShellService.kt").readText()
    private val stubBody = source.substring(source.indexOf("IShellService.Stub()"))

    private val aidlMethods = IShellService::class.java.declaredMethods
        .filter { !it.isSynthetic && it.declaringClass == IShellService::class.java }
        .map { it.name }
        .toSortedSet()

    @Test fun `the interface has the methods this test expects to see`() {
        listOf("openSessionHandle", "resizeSession", "closeSession", "openSession", "run", "getInfo")
            .forEach { assertTrue("$it missing from IShellService", it in aidlMethods) }
    }

    @Test fun `every interface method calls enforceCaller first`() {
        aidlMethods.forEach { name ->
            val start = stubBody.indexOf("override fun $name(")
            assertTrue("ShellService does not override $name", start >= 0)
            val open = stubBody.indexOf("{", start)
            val firstStatement = stubBody.substring(open + 1).trimStart().lineSequence().first().trim()
            assertEquals("$name must start with enforceCaller()", "enforceCaller()", firstStatement)
        }
    }

    @Test fun `the service overrides nothing the interface does not have`() {
        val overridden = Regex("override fun (\\w+)\\(").findAll(stubBody).map { it.groupValues[1] }.toSet()
        assertEquals(aidlMethods, overridden.toSortedSet())
    }
}
