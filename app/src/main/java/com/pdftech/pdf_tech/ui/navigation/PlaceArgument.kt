package com.pdftech.pdf_tech.ui.navigation

import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.ui.browse.PLACE_ARGUMENT

private const val PHONE = "phone"
private const val VOLUMES = "volumes"
private const val DISK = "disk:"
private const val TREE = "tree:"

/** Le lieu de l'écran des fichiers (D-069, 2). */
internal val placeArgument = TextArgument(
    key = PLACE_ARGUMENT,
    kind = Place::class.java,
    write = { place ->
        when (place) {
            Place.Phone -> PHONE
            Place.Volumes -> VOLUMES
            is Place.Disk -> DISK + place.path
            is Place.Tree -> TREE + place.uri
        }
    },
    read = { text ->
        when {
            text == PHONE -> Place.Phone
            text == VOLUMES -> Place.Volumes
            text.startsWith(DISK) -> Place.Disk(text.removePrefix(DISK))
            else -> Place.Tree(text.removePrefix(TREE))
        }
    },
)
