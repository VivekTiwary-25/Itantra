package com.chmod777.itantra.speechtext

import java.text.Normalizer

/**
 * Names the English model should expect: those of the user's contacts, and Indian cities. It then prefers
 * "Kishore" to "key shore" when both would fit the sound. The names go to the speech engine on this phone, and
 * nowhere else: never into a log.
 */
object NameHints {
    /** Tried on real recordings. With 3.0 it heard names that nobody had said, so never go above this. */
    const val SCORE = 1.5f
    const val MOST_WORDS = 300
    private const val SHORTEST = 4
    private val MARKS = Regex("\\p{M}+")

    /** Only plain letters. The engine takes other signs for orders, and logs a name that it cannot spell. */
    fun words(contactNames: List<String>): List<String> {
        val own = contactNames.asSequence()
            .flatMap { name -> Normalizer.normalize(name, Normalizer.Form.NFD).replace(MARKS, "").split(NOT_A_LETTER) }
            .filter { word -> word.length >= SHORTEST && word.all { it in 'A'..'Z' || it in 'a'..'z' } }
            .map { it.lowercase().replaceFirstChar(Char::uppercaseChar) }
            .filter { it.lowercase() !in ORDINARY }
        return (PLACES.asSequence() + own).distinct().take(MOST_WORDS).toList()
    }

    /** As the engine wants it. */
    fun line(contactNames: List<String>): String = words(contactNames).joinToString("/")

    /** The engine's list of word pieces, from the model's tokens.txt: each piece, a tab, and minus its number. */
    fun pieces(tokens: List<String>): String = tokens.filter { it.isNotBlank() }.map { line ->
        val at = line.lastIndexOf(' ')
        val number = line.substring(at + 1).toIntOrNull()
        require(at > 0 && number != null) { "not a list of tokens" }
        line.substring(0, at) to number
    }.filter { it.first != "<blk>" }.joinToString("") { (piece, number) -> "$piece\t${-number}\n" }

    /** Letters of any script stay together, so that half a word in another script is not taken for a name. */
    private val NOT_A_LETTER = Regex("[^\\p{L}]+")

    /** Cities and places that the model often gets wrong. Short ones and ordinary words are left out. */
    private val PLACES = (
        "Agartala Agra Ahmedabad Aizawl Ajmer Aligarh Allahabad Amravati Amritsar Andheri Assam Aurangabad Bareilly Belagavi Bengaluru " +
            "Bangalore Bhopal Bhubaneswar Bihar Bikaner Chandigarh Chennai Coimbatore Cuttack Darjeeling Dehradun Delhi Dhanbad Dharavi " +
            "Faridabad Gangtok Ghaziabad Gorakhpur Gujarat Gurgaon Gurugram Guwahati Gwalior Haridwar Haryana Hubballi Hyderabad Imphal " +
            "Indore Itanagar Jabalpur Jaipur Jaisalmer Jalandhar Jammu Jamshedpur Jharkhand Jodhpur Kanpur Karnataka Kashmir Kerala " +
            "Kochi Kohima Kolhapur Kolkata Kozhikode Lucknow Ludhiana Madurai Mangaluru Meerut Mumbai Mysuru Nagpur Nashik Noida Odisha " +
            "Patna Prayagraj Puducherry Pune Punjab Raipur Rajasthan Rajkot Ranchi Rishikesh Shillong Shimla Siliguri Srinagar Surat " +
            "Thane Thiruvananthapuram Tiruchirappalli Tirupati Udaipur Ujjain Vadodara Varanasi Vijayawada Visakhapatnam Warangal"
        ).split(' ').filter { it.length >= SHORTEST }

    /** Common English words, and names that are also words. Hearing one of these must not be bent towards a contact. */
    private val ORDINARY = (
        "able about above accident across actually address after again against ahead alarm alert alive allow almost alone along already also always " +
            "ambulance among anger angel anna another answer anybody anyone anything anyway apple april area aren around arrive arrived asked asking aunt aunty august " +
            "away baby back badly bank battery beach bear beat beauty because become been before began begin behind being believe bell below beside best better " +
            "between beyond bhai bill bishop black bleed bleeding blood blue boat body book boss both bottom boys brave bread break breathe breathing bridge bright " +
            "bring broke broken brook brother brown building burn burning bus busy call called calling calm came camp cannot care careful carry case catch " +
            "caught center chance change charge charlie check chief child children church city clean clear cliff climb clinic close closed cloud coach coast coffee " +
            "cold college colony come comes coming cook cool copy corner could count country couple course cousin cover crash cross crowd crying daddy daily " +
            "dance danger dark daughter dawn days dead deal dear december decide deep didi different difficult dinner direction dirty doctor does doing done door " +
            "double down dream dress drew drink drive driver drop drown drowning during each earl early earth easily east easy eight either electricity else " +
            "emergency empty engine enough enter entrance even evening ever every everybody everyone everything exactly exit extra eyes face fact fair faith " +
            "fall fallen family farm fast father february feel feeling feet fell felt field fifteen fifty fight fill find fine finger finish fire first five " +
            "flat flood floor flower follow food foot force forest forget found four fourth frank free fresh friday friend friends from front full game garden " +
            "gate gave gently getting girl girls give given glass goes going gold gone good grace grand grandfather grandmother grant great green ground group " +
            "guard guess guide guys hair half hall hand hands happen happened happy hard harm haven having head health hear heard heart heat heavy hello help " +
            "helping here hers hide high hill hold home honey hope horse hospital hotel hour hours house hunter hurry hurt husband important inside instead " +
            "iris ivory jack january jewel john join july jump june just keep kept kids kind king kitchen knee knew know known lady lake land lane large last late " +
            "later laugh laura lead leader learn least leave left legs less letter level life lift light like lily line list listen little live living local lock " +
            "long look looking lord lost loud love lovely lower lucky lunch made main make making male many march maria mark market mary master matter maybe " +
            "mean medicine meet meeting member mercy message metro middle midnight might mile milk miller mind mine minute minutes miss mobile moment monday money " +
            "month moon more morning most mother mountain mouth move moving much mummy music must name near need needs neither nervous never news next nice " +
            "night nine nobody noise none noon normal north nose note nothing november number nurse october off office often okay older olive once only open " +
            "opposite orange order other others ours outside over page pain palace panic papa paper park part party pass past path patient patience paul peace " +
            "pearl people perhaps person peter phone photo pick picture piece place plan plane platform play please point police poor pradesh prince princess " +
            "probably problem promise public pull push quick quickly quiet quite rain rainy ready real really reason rescue rest rich ride right ring river road " +
            "robin rock rocky roof room rope rose round ruby running safe safely safety said same sand sandy saturday save saying school second section security seem " +
            "seen self send sense sent september serious seven several shall shop short should shoulder shout show sick side signal silver simple since " +
            "single sister sitting sixty skin sleep slow slowly small smoke snake snow soft some somebody someone something sometimes somewhere song soon sorry " +
            "sound south speak special spring stand star start started station stay steps still stone stood stop store storm straight street strong student " +
            "stuck such sugar summer sunday sunny sure sweet sweety swim table take taken taking talk talking tall teacher team tell temple than thank thanks " +
            "that their them then there these they thing things think third thirst thirsty thirty this those though thought three through thursday tiger till " +
            "time times tired today together told tomorrow tonight took tooth total towards tower town traffic train tree tried trouble truck true trust truth " +
            "trying tuesday turn twelve twenty twice uncle under understand until upon upstairs urgent used user using usual very victor village violet visit " +
            "voice wait waiting walk walking wall want wanted warm water wave weak wear weather wednesday week well went were west what wheel when where " +
            "which while white whole whom whose wife will window winter with within without woman women wood word work worker working world worried worry worse worst " +
            "would wound write wrong year years yellow yesterday young your yours zero"
        ).split(' ').toSet()
}
