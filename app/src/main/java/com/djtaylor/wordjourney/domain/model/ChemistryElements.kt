package com.djtaylor.wordjourney.domain.model

import kotlin.random.Random

object ChemistryElements {
    private val elements = listOf(
        "HYDROGEN" to "H", "HELIUM" to "He", "LITHIUM" to "Li", "BERYLLIUM" to "Be",
        "BORON" to "B", "CARBON" to "C", "NITROGEN" to "N", "OXYGEN" to "O",
        "FLUORINE" to "F", "NEON" to "Ne", "SODIUM" to "Na", "MAGNESIUM" to "Mg",
        "ALUMINIUM" to "Al", "SILICON" to "Si", "PHOSPHORUS" to "P", "SULFUR" to "S",
        "CHLORINE" to "Cl", "ARGON" to "Ar", "POTASSIUM" to "K", "CALCIUM" to "Ca",
        "SCANDIUM" to "Sc", "TITANIUM" to "Ti", "VANADIUM" to "V", "CHROMIUM" to "Cr",
        "MANGANESE" to "Mn", "IRON" to "Fe", "COBALT" to "Co", "NICKEL" to "Ni",
        "COPPER" to "Cu", "ZINC" to "Zn", "GALLIUM" to "Ga", "GERMANIUM" to "Ge",
        "ARSENIC" to "As", "SELENIUM" to "Se", "BROMINE" to "Br", "KRYPTON" to "Kr",
        "RUBIDIUM" to "Rb", "STRONTIUM" to "Sr", "YTTRIUM" to "Y", "ZIRCONIUM" to "Zr",
        "NIOBIUM" to "Nb", "MOLYBDENUM" to "Mo", "TECHNETIUM" to "Tc", "RUTHENIUM" to "Ru",
        "RHODIUM" to "Rh", "PALLADIUM" to "Pd", "SILVER" to "Ag", "CADMIUM" to "Cd",
        "INDIUM" to "In", "TIN" to "Sn", "ANTIMONY" to "Sb", "TELLURIUM" to "Te",
        "IODINE" to "I", "XENON" to "Xe", "CAESIUM" to "Cs", "BARIUM" to "Ba",
        "LANTHANUM" to "La", "CERIUM" to "Ce", "PRASEODYMIUM" to "Pr", "NEODYMIUM" to "Nd",
        "PROMETHIUM" to "Pm", "SAMARIUM" to "Sm", "EUROPIUM" to "Eu", "GADOLINIUM" to "Gd",
        "TERBIUM" to "Tb", "DYSPROSIUM" to "Dy", "HOLMIUM" to "Ho", "ERBIUM" to "Er",
        "THULIUM" to "Tm", "YTTERBIUM" to "Yb", "LUTETIUM" to "Lu", "HAFNIUM" to "Hf",
        "TANTALUM" to "Ta", "TUNGSTEN" to "W", "RHENIUM" to "Re", "OSMIUM" to "Os",
        "IRIDIUM" to "Ir", "PLATINUM" to "Pt", "GOLD" to "Au", "MERCURY" to "Hg",
        "THALLIUM" to "Tl", "LEAD" to "Pb", "BISMUTH" to "Bi", "POLONIUM" to "Po",
        "ASTATINE" to "At", "RADON" to "Rn", "FRANCIUM" to "Fr", "RADIUM" to "Ra",
        "ACTINIUM" to "Ac", "THORIUM" to "Th", "PROTACTINIUM" to "Pa", "URANIUM" to "U",
        "NEPTUNIUM" to "Np", "PLUTONIUM" to "Pu", "AMERICIUM" to "Am", "CURIUM" to "Cm",
        "BERKELIUM" to "Bk", "CALIFORNIUM" to "Cf", "EINSTEINIUM" to "Es", "FERMIUM" to "Fm",
        "MENDELEVIUM" to "Md", "NOBELIUM" to "No", "LAWRENCIUM" to "Lr", "RUTHERFORDIUM" to "Rf",
        "DUBNIUM" to "Db", "SEABORGIUM" to "Sg", "BOHRIUM" to "Bh", "HASSIUM" to "Hs",
        "MEITNERIUM" to "Mt", "DARMSTADTIUM" to "Ds", "ROENTGENIUM" to "Rg", "COPERNICIUM" to "Cn",
        "NIHONIUM" to "Nh", "FLEROVIUM" to "Fl", "MOSCOVIUM" to "Mc", "LIVERMORIUM" to "Lv",
        "TENNESSINE" to "Ts", "OGANESSON" to "Og"
    ).shuffled(Random(2531))

    val size: Int get() = elements.size
    fun word(level: Int): String = elements[(level - 1).coerceIn(0, elements.lastIndex)].first
    fun symbol(word: String): String? = elements.firstOrNull { it.first == word.uppercase() }?.second
    fun contains(word: String): Boolean = symbol(word) != null
}