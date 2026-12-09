package dev.wifix.data

import android.util.Base64
import android.util.Xml
import java.io.ByteArrayInputStream
import org.xmlpull.v1.XmlPullParser

/**
 * Legge un file .eap-config (profilo eduroam CAT): metodo EAP, fase 2,
 * identità anonima, server RADIUS e certificati CA. Tutto offline.
 *
 * Codici (eap-metadata.xsd): EAP 13=TLS 21=TTLS 25=PEAP;
 * inner NonEAP 1=PAP 2=MSCHAP 3=MSCHAPv2; inner EAP 26=MSCHAPv2 6=GTC.
 */
object EapConfigParser {

    data class Result(val profile: EnterpriseProfile, val notes: List<String>)

    private class Method {
        var outer = -1
        var innerEap = -1
        var innerNonEap = -1
        val ca = mutableListOf<ByteArray>()
        val serverIds = mutableListOf<String>()
        var outerIdentity = ""
        var suffix = ""
    }

    private val WS = Regex("\\s")

    fun parse(bytes: ByteArray, base: EnterpriseProfile = EnterpriseProfile()): Result {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(bytes), null)

        val methods = mutableListOf<Method>()
        val ssids = mutableListOf<String>()
        val path = ArrayList<String>()
        var current: Method? = null
        var globalOuterId = ""
        var globalSuffix = ""

        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    path.add(name)
                    if (name == "AuthenticationMethod" && path.count { it == "AuthenticationMethod" } == 1) {
                        current = Method().also { methods.add(it) }
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty() && path.isNotEmpty()) {
                        val tag = path[path.size - 1]
                        val parent = if (path.size >= 2) path[path.size - 2] else ""
                        val inInner = path.contains("InnerAuthenticationMethod")
                        val m = current
                        when {
                            m != null && tag == "Type" && parent == "EAPMethod" && !inInner -> m.outer = text.toIntOrNull() ?: -1
                            m != null && tag == "Type" && parent == "EAPMethod" && inInner -> m.innerEap = text.toIntOrNull() ?: -1
                            m != null && tag == "Type" && parent == "NonEAPAuthMethod" -> m.innerNonEap = text.toIntOrNull() ?: -1
                            m != null && tag == "CA" ->
                                runCatching { Base64.decode(text.replace(WS, ""), Base64.DEFAULT) }.getOrNull()?.let { m.ca.add(it) }
                            m != null && tag == "ServerID" -> m.serverIds.add(text)
                            tag == "OuterIdentity" -> if (m != null) m.outerIdentity = text else globalOuterId = text
                            tag == "InnerIdentitySuffix" -> if (m != null) m.suffix = text else globalSuffix = text
                            tag == "SSID" -> ssids.add(text)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = if (path.isNotEmpty()) path.removeAt(path.size - 1) else ""
                    if (name == "AuthenticationMethod" && path.none { it == "AuthenticationMethod" }) current = null
                }
            }
            ev = parser.next()
        }

        // Primo metodo supportato, nell'ordine di preferenza del file
        val m = methods.firstOrNull { it.outer == 21 || it.outer == 25 }
            ?: throw IllegalArgumentException(
                if (methods.any { it.outer == 13 }) "Il profilo usa EAP-TLS (certificato personale): non supportato."
                else "Nel file non c'è un metodo TTLS o PEAP.",
            )

        val phase2 = when {
            m.innerNonEap == 1 -> "PAP"
            m.innerNonEap == 2 -> "MSCHAP"
            m.innerNonEap == 3 -> "MSCHAPV2"
            m.innerEap == 26 -> "MSCHAPV2"
            m.innerEap == 6 -> "GTC"
            else -> base.phase2
        }
        val validCa = m.ca.filter { CertUtils.fromDer(it) != null }
        val notes = mutableListOf<String>()
        if (validCa.isEmpty()) notes.add("Il file non contiene certificati CA validi: aggiungilo a mano.")
        if (m.serverIds.isEmpty()) notes.add("Il file non indica il nome del server: inseriscilo a mano.")
        val suffix = m.suffix.ifBlank { globalSuffix }
        if (suffix.isNotBlank()) notes.add("L'identità deve terminare con @$suffix")

        val profile = base.copy(
            ssid = ssids.firstOrNull { it == "eduroam" } ?: ssids.firstOrNull() ?: base.ssid,
            eap = if (m.outer == 21) "TTLS" else "PEAP",
            phase2 = phase2,
            domain = m.serverIds.joinToString(";").ifBlank { base.domain },
            anonymousIdentity = m.outerIdentity.ifBlank { globalOuterId }.ifBlank { base.anonymousIdentity },
            caDer = validCa.ifEmpty { base.caDer },
        )
        return Result(profile, notes)
    }
}
