package de.sprachnotizen.app.organizer

import de.sprachnotizen.app.organizer.ShoppingCategory.*

/**
 * Ordnet Einkaufs-Einträge einer Abteilung zu. Im Wort zählt der hinterste Treffer (Apfelsaft = Saft),
 * bei gleichem Ende der längste (Reis vor Eis). Bei mehreren Wörtern zählt das erste bekannte (Joghurt Erdbeere).
 */
object ShoppingCategoryMapper {

    private val KEYWORDS: Map<ShoppingCategory, List<String>> = mapOf(
        OBST to listOf("obst", "apfel", "äpfel", "banane", "birne", "orange", "mandarine", "zitrone", "limette", "beere",
            "traube", "mango", "avocado", "kiwi", "melone", "ananas", "pfirsich", "nektarine", "aprikose", "pflaume", "kirsche"),
        GEMUESE to listOf("gemüse", "karotte", "möhre", "kartoffel", "tomate", "gurke", "paprika", "zwiebel", "knoblauch",
            "brokkoli", "spinat", "salat", "zucchini", "aubergine", "kürbis", "lauch", "sellerie", "champignon",
            "blumenkohl", "radieschen", "ingwer", "spargel", "fenchel"),
        NUDELN_REIS to listOf("nudel", "pasta", "spaghetti", "penne", "reis", "mehl", "hafer", "linse", "müsli", "zucker",
            "couscous", "bulgur", "quinoa", "grieß", "nüsse", "erdnussbutter", "studentenfutter"),
        GEWUERZE to listOf("gewürz", "salz", "pfeffer", "paprikapulver", "paprika edelsüß", "curry", "zimt", "kümmel", "kurkuma",
            "oregano", "basilikum", "thymian", "rosmarin", "muskat", "chili", "lorbeer", "brühe"),
        OELE to listOf("öl", "öle", "essig"),
        KONSERVEN to listOf("mais", "kichererbse", "kidneybohne", "passierte tomate", "gehackte tomate",
            "tomatenmark", "tomatensauce", "tomatensoße", "thunfisch", "pesto", "apfelmus", "sauerkraut", "oliven"),
        GETRAENKE to listOf("wasser", "saft", "milch", "hafermilch", "mandelmilch", "kokosmilch", "cola", "eistee", "eiskaffee",
            "sprudel", "limonade", "schorle", "bier"),
        KAFFEE_TEE to listOf("kaffee", "kaffe", "espresso", "cappuccino", "tee", "teebeutel", "kakao"),
        DROGERIE to listOf("drogerie", "shampoo", "duschgel", "seife", "zahnpasta", "zahncreme", "zahnbürste", "zahnseide", "deo",
            "deodorant", "toilettenpapier", "klopapier", "taschentuch", "taschentücher", "küchenrolle", "waschmittel",
            "weichspüler", "spülmittel", "spülmaschinentab", "reiniger", "putzmittel", "müllbeutel", "müllsack", "sonnencreme",
            "handcreme", "rasier", "windel", "tampon", "slipeinlage", "wattepad", "wattestäbchen", "pflaster", "haarspray"),
        // Nicht „hund“: das steckt auch in „hundert“
        TIERBEDARF to listOf("tierbedarf", "futter", "katzen", "leckerli", "kauknochen", "hundekeks", "hundesnack", "kotbeutel"),
        KUEHLUNG to listOf("tofu", "joghurt", "jogurt", "butter", "margarine", "käse", "aufstrich", "quark", "sahne",
            "schmand", "eier", "hefe", "buttermilch"),
        TK to listOf("pizza", "pommes", "erbse", "eis", "fischstäbchen"),
    )

    /** Bleiben auch als Dose in ihrer Abteilung (Dose Cola, Dose Katzenfutter) */
    private val NOT_CANNED = setOf(GETRAENKE, KAFFEE_TEE, TIERBEDARF, DROGERIE)

    private val COUNT = Regex("""^(?:\d+(?:[.,]\d+)?|ein|eine|einen|zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf)\s*x?\s+""")
    private val SEPARATORS = Regex("""[^\p{L}\p{N}]+""")

    /** Schlüssel für gemerkte Korrekturen: klein geschrieben, ohne Anzahl („Zwei Gurken“ = „Gurken“) */
    fun overrideKey(label: String) = ShoppingRules.normalize(label).replace(COUNT, "")

    /**
     * [override] liefert eine gemerkte Zuordnung; sie hat Vorrang. Gelernte Wörter wirken auch in längeren
     * Einträgen: Nach „Chunks“ = Kühlung landen auch „Vegane Chunks“ dort.
     */
    fun categorize(label: String, override: (String) -> ShoppingCategory? = { null }): ShoppingCategory {
        override(overrideKey(label))?.let { return it }
        val text = ShoppingRules.normalize(label)
        val tokens = text.split(SEPARATORS).filter { it.isNotEmpty() }
        if (tokens.any { it == "tk" || "tiefkühl" in it || "tiefgekühlt" in it || "gefroren" in it }) return TK
        val found = phrase(text) ?: tokens.firstNotNullOfOrNull { override(it) ?: match(it) }
        if (found !in NOT_CANNED && tokens.any { it.startsWith("dose") || it.startsWith("konserve") }) return KONSERVEN
        return found ?: SONSTIGES
    }

    private fun phrase(text: String): ShoppingCategory? =
        KEYWORDS.entries.firstOrNull { (_, words) -> words.any { ' ' in it && it in text } }?.key

    private class Hit(val end: Int, val length: Int, val category: ShoppingCategory)

    private fun match(token: String): ShoppingCategory? = KEYWORDS.entries.flatMap { (cat, words) ->
        words.mapNotNull { w ->
            // Kurze Wörter nur am Wortende (bis 3 Buchstaben) bzw. am Anfang oder Ende (4 Buchstaben)
            val at = when {
                w.length <= 4 && token.endsWith(w) -> token.length - w.length
                w.length == 4 && token.startsWith(w) -> 0
                w.length <= 4 -> -1
                else -> token.lastIndexOf(w)
            }
            if (at < 0) null else Hit(at + w.length, w.length, cat)
        }
    }.maxWithOrNull(compareBy({ it.end }, { it.length }))?.category
}
