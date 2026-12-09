package dev.wifix.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Configurazione 802.1X (es. eduroam con TTLS/PAP). */
data class EnterpriseProfile(
    val ssid: String = "eduroam",
    val eap: String = "TTLS",          // TTLS | PEAP
    val phase2: String = "PAP",        // PAP | MSCHAPV2 | MSCHAP | GTC
    val identity: String = "",
    val anonymousIdentity: String = "",
    val password: String = "",
    val domain: String = "",           // nome/i server RADIUS, separati da ';'
    val caDer: List<ByteArray> = emptyList(),
    val wpa3: Boolean = false,
) {
    fun caCertificates(): List<X509Certificate> = caDer.mapNotNull { CertUtils.fromDer(it) }

    /** Cosa manca per collegarsi in modo sicuro (vuoto = tutto ok). */
    fun missing(): List<String> = buildList {
        if (identity.isBlank()) add("identità")
        if (password.isBlank()) add("password")
        if (caCertificates().isEmpty()) add("certificato CA")
        if (domain.isBlank()) add("dominio del server")
    }

    fun caSummary(): String {
        val certs = caCertificates()
        if (certs.isEmpty()) return "Nessun certificato CA"
        val df = SimpleDateFormat("dd/MM/yyyy", Locale.ITALY)
        return certs.joinToString("\n") { c ->
            val name = c.subjectX500Principal.name
            val cn = name.split(",").map { it.trim() }.firstOrNull { it.startsWith("CN=") }?.removePrefix("CN=") ?: name
            "$cn (scade ${df.format(c.notAfter)})"
        }
    }

    // ByteArray non ha equals strutturale: confrontiamo i contenuti.
    override fun equals(other: Any?): Boolean =
        other is EnterpriseProfile && ssid == other.ssid && eap == other.eap && phase2 == other.phase2 &&
            identity == other.identity && anonymousIdentity == other.anonymousIdentity &&
            password == other.password && domain == other.domain && wpa3 == other.wpa3 &&
            caDer.size == other.caDer.size && caDer.indices.all { caDer[it].contentEquals(other.caDer[it]) }

    override fun hashCode(): Int = ssid.hashCode() * 31 + identity.hashCode()
}

object CertUtils {
    private val PEM = Regex("-----BEGIN CERTIFICATE-----(.+?)-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL)
    private val WS = Regex("\\s")

    fun fromDer(der: ByteArray): X509Certificate? = runCatching {
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }.getOrNull()

    /** Accetta PEM (anche più certificati concatenati) o DER. Ritorna i DER validi. */
    fun parseAny(bytes: ByteArray): List<ByteArray> {
        val text = String(bytes, Charsets.ISO_8859_1)
        val pem = PEM.findAll(text).mapNotNull { m ->
            runCatching { Base64.decode(m.groupValues[1].replace(WS, ""), Base64.DEFAULT) }.getOrNull()
        }.filter { fromDer(it) != null }.toList()
        if (pem.isNotEmpty()) return pem
        if (fromDer(bytes) != null) return listOf(bytes)
        return runCatching {
            CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes)).map { it.encoded }
        }.getOrDefault(emptyList())
    }
}

/** AES-256-GCM con chiave non esportabile nel Keystore hardware (Titan M2 sul Pixel). */
object SecretBox {
    private const val ALIAS = "wifitroubleshooter_profile_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(data: String): String? = runCatching {
        val all = Base64.decode(data, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun deleteKey() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }
}

/** Profili solo nella memoria privata dell'app; password cifrata col Keystore. */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    fun all(): List<EnterpriseProfile> {
        val arr = runCatching { JSONArray(prefs.getString("list", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i -> runCatching { decode(arr.getJSONObject(i)) }.getOrNull() }
    }

    fun find(ssid: String): EnterpriseProfile? = all().firstOrNull { it.ssid == ssid }

    fun save(p: EnterpriseProfile) = write(all().filterNot { it.ssid == p.ssid } + p)

    fun delete(ssid: String) = write(all().filterNot { it.ssid == ssid })

    // --- Password reti Personal (WPA2-PSK / WPA3-SAE), cifrate come sopra ---
    private val psk = context.getSharedPreferences("psk", Context.MODE_PRIVATE)

    fun savePsk(ssid: String, password: String) = psk.edit().putString(ssid, SecretBox.encrypt(password)).apply()

    fun findPsk(ssid: String): String? = psk.getString(ssid, null)?.let { SecretBox.decrypt(it) }

    fun pskSsids(): List<String> = psk.all.keys.sorted()

    fun deletePsk(ssid: String) = psk.edit().remove(ssid).apply()

    // --- "Questa rete è salvata nelle Impostazioni?" (risposta dell'utente, per SSID) ---
    private val savedFlags = context.getSharedPreferences("system_saved", Context.MODE_PRIVATE)

    fun savedInSystem(ssid: String): Boolean? =
        if (savedFlags.contains(ssid)) savedFlags.getBoolean(ssid, false) else null

    fun setSavedInSystem(ssid: String, saved: Boolean) = savedFlags.edit().putBoolean(ssid, saved).apply()

    fun clear() {
        prefs.edit().clear().apply()
        psk.edit().clear().apply()
        savedFlags.edit().clear().apply()
        SecretBox.deleteKey()
    }

    private fun write(list: List<EnterpriseProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(encode(it)) }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    private fun encode(p: EnterpriseProfile) = JSONObject().apply {
        put("ssid", p.ssid); put("eap", p.eap); put("phase2", p.phase2)
        put("identity", p.identity); put("anon", p.anonymousIdentity); put("domain", p.domain)
        put("wpa3", p.wpa3)
        put("pw", if (p.password.isEmpty()) "" else SecretBox.encrypt(p.password))
        put("ca", JSONArray().apply { p.caDer.forEach { put(Base64.encodeToString(it, Base64.NO_WRAP)) } })
    }

    private fun decode(o: JSONObject): EnterpriseProfile {
        val ca = o.optJSONArray("ca") ?: JSONArray()
        val pw = o.optString("pw", "")
        return EnterpriseProfile(
            ssid = o.getString("ssid"),
            eap = o.optString("eap", "TTLS"),
            phase2 = o.optString("phase2", "PAP"),
            identity = o.optString("identity", ""),
            anonymousIdentity = o.optString("anon", ""),
            domain = o.optString("domain", ""),
            wpa3 = o.optBoolean("wpa3", false),
            password = if (pw.isEmpty()) "" else SecretBox.decrypt(pw) ?: "",
            caDer = (0 until ca.length()).map { Base64.decode(ca.getString(it), Base64.NO_WRAP) },
        )
    }
}
