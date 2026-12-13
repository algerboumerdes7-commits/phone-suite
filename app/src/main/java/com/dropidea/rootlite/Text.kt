package com.dropidea.rootlite

/** يعزل نصًا لاتينيًا أو رقمًا داخل جملة عربية كي لا يختلط ترتيب الأقواس والرموز. */
fun iso(s: String): String = "\u2068" + s + "\u2069"
