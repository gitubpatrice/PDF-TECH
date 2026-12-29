package com.pdftech.pdf_tech.core

import javax.inject.Qualifier

/**
 * La portée de l'appli : ce qui doit finir même son écran quitté (l'effacement d'un espace, le chien de garde du moteur,
 * ce que fait le démarrage). Une publication, elle, s'annule avec son écran. Un échec n'y annule que son propre travail.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

/** Le dispatcher des lectures et écritures qui bloquent ; les tests donnent le leur (R-06). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/** Le dispatcher de ce qui calcule longtemps : trier des milliers de noms. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ComputeDispatcher
