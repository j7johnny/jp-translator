package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import java.net.URLClassLoader
import java.security.Provider

/**
 * APK 不打包 BouncyCastle 的 Picnic、SIKE 參數表（app/build.gradle.kts 的 resources.excludes）。
 * 檢查 pdfbox 用得到的部分（整個 BouncyCastleProvider）從頭到尾不會去讀它們。
 */
class PackagingTest {
    /** 和手機上一樣找不到那些檔案的類別載入器，並記下誰去要過。 */
    private class ApkLike(jars: Array<URL>, parent: ClassLoader) : URLClassLoader(jars, parent) {
        val asked = mutableListOf<String>()

        override fun getResource(name: String): URL? {
            if (EXCLUDED.matches(name)) {
                asked += name
                return null
            }
            return super.getResource(name)
        }
    }

    private fun loader(): ApkLike {
        val provider = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider")
        val platform = ClassLoader::class.java.getMethod("getPlatformClassLoader").invoke(null) as ClassLoader
        return ApkLike(arrayOf(provider.protectionDomain!!.codeSource!!.location!!), platform)
    }

    @Test
    fun bouncy_castle_works_without_the_excluded_tables() {
        val loader = loader()
        val provider = loader.loadClass("org.bouncycastle.jce.provider.BouncyCastleProvider")
            .getDeclaredConstructor().newInstance() as Provider
        // PDF 的憑證加密會用到的演算法都建立得起來
        for ((type, algorithm) in listOf(
            "Cipher" to "AES", "Cipher" to "RSA", "Cipher" to "RC2", "MessageDigest" to "SHA-256", "MessageDigest" to "SHA-1",
            "KeyFactory" to "RSA", "CertificateFactory" to "X.509", "KeyStore" to "PKCS12", "AlgorithmParameters" to "AES",
        )) {
            val service = provider.getService(type, algorithm)
            assertTrue("$type.$algorithm", service != null && service.newInstance(null) != null)
        }
        assertEquals(emptyList<String>(), loader.asked)
    }

    /** 對照組：真的用到 SIKE 時，上面的方法抓得到。 */
    @Test
    fun the_check_notices_when_a_table_is_read() {
        val loader = loader()
        runCatching { Class.forName("org.bouncycastle.pqc.crypto.sike.SIKEParameters", true, loader) }
        assertTrue(loader.asked.isNotEmpty())
    }

    private companion object {
        val EXCLUDED = Regex("""/?org/bouncycastle/pqc/crypto/(picnic|sike)/[^/]*\.properties""")
    }
}
