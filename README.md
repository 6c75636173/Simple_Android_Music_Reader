# Lecteur

**Lecteur** est une application Android légère pour écouter les fichiers audio déjà présents sur votre appareil. Elle privilégie une expérience simple, rapide et locale : aucune bibliothèque en ligne, aucun compte et aucun abonnement ne sont nécessaires.

## Présentation

L’application explore votre stockage pour retrouver les morceaux visibles par Android, puis vous permet de les parcourir, de les organiser et de les écouter dans une interface disponible en thème clair ou sombre.

Le projet reste volontairement compact. Il sert également de terrain d’expérimentation pour Kotlin, Jetpack Compose et Media3.

## Fonctionnalités

- Lecture des fichiers audio locaux accessibles depuis Android.
- Recherche par titre ou par artiste.
- Classement par titre, artiste, date d’ajout ou durée.
- Navigation par titres, artistes, albums, dossiers, favoris, playlists ou écoute récente.
- Création et gestion de playlists locales.
- Ajout de morceaux à une file de lecture ou lancement d’un titre juste après le morceau en cours.
- Lecture aléatoire, répétition de la file et répétition d’un seul titre.
- Gestion de la file : changement d’ordre et fermeture directe depuis l’application.
- Favoris synchronisés avec la notification et l’écran verrouillé.
- Modification locale du titre et de l’artiste, sans modification du fichier audio.
- Affichage des paroles intégrées lorsque celles-ci sont disponibles dans le fichier.
- Affichage des pochettes intégrées ou proposées par Android.
- Minuteur d’arrêt configurable.
- Égaliseur sur les basses et les aigus, normalisation du volume, fondu enchaîné et lecture sans interruption.
- Reprise de la lecture au même endroit.
- Lecture en arrière-plan avec notification multimédia.
- Widget Android permettant de revenir au morceau précédent, de mettre en pause ou de lancer le morceau suivant.
- Choix du thème clair, sombre ou automatique.
- Détection des dossiers personnalisés, rescan de la bibliothèque et masquage des doublons.

## Prérequis

- Android Studio avec le SDK Android **API 35**.
- JDK **17**.
- Android **8.0 (API 26)** ou supérieur.
- Des fichiers audio visibles par MediaStore sur votre appareil.

## Compiler l’application

1. Ouvrez Android Studio.
2. Ouvrez le dossier `LecteurMusique`.
3. Attendez la synchronisation Gradle. Android Studio vous proposera d’installer les composants SDK nécessaires le cas échéant.
4. Dans le menu, choisissez **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
5. Attendez la fin de la compilation.
6. Cliquez sur **locate** dans la notification pour ouvrir le dossier contenant l’APK.

L’APK de débogage est généré ici :

```text
LecteurMusique/app/build/outputs/apk/debug/app-debug.apk
```

Vous pouvez ensuite copier cet APK sur votre appareil Android pour l’installer.

## Première utilisation

Au lancement, autorisez l’application à accéder aux fichiers audio :

- Sur Android 13 ou supérieur : autorisation d’accès aux fichiers audio.
- Sur Android 13 ou supérieur : autorisation d’affichage des notifications pour la lecture en arrière-plan.
- Sur Android 12 ou inférieur : autorisation de lecture du stockage.

La bibliothèque est analysée automatiquement. Vous pouvez également ajouter vos propres dossiers depuis les réglages.

## Utilisation

- Touchez un morceau pour le lire.
- Utilisez les boutons précédent, lecture/pause et suivant pour contrôler la lecture.
- Touchez le cœur pour ajouter ou retirer un titre des favoris.
- Utilisez les onglets pour parcourir vos titres par catégorie.
- Ouvrez le menu d’un titre pour le lire ensuite, l’ajouter à la file, modifier ses informations ou l’ajouter à une playlist.
- Ouvrez la file de lecture pour réorganiser les morceaux.
- Activez le minuteur d’arrêt pour mettre la lecture en pause après une durée choisie.
- Consultez les réglages pour ajuster l’égaliseur, le fondu, la lecture continue, le thème ou les dossiers analysés.

## Périmètre et limites

- L’application lit uniquement des fichiers locaux visibles par MediaStore.
- Elle ne propose ni catalogue en ligne, ni streaming, ni synchronisation cloud.
- L’analyse est limitée aux dossiers configurés, avec notamment `Music` sur le stockage interne et la carte SD selon les volumes disponibles.
- Les informations modifiées dans l’application sont enregistrées localement ; elles ne modifient pas les métadonnées du fichier.
- Certaines fonctions peuvent dépendre des capacités audio de l’appareil.
- La pochette et les paroles ne sont disponibles que si Android ou le fichier les fournit.

## Technologies

- Kotlin
- Jetpack Compose
- Material 3
- AndroidX Media3
- ExoPlayer
- Gradle
- Android Gradle Plugin 8.7.3

## Structure du projet

```text
LecteurMusique/
├── app/
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/lucas/musique/
│       │   ├── MainActivity.kt
│       │   ├── PlaybackService.kt
│       │   ├── Utils.kt
│       │   └── Widget.kt
│       └── res/
├── build.gradle.kts
└── settings.gradle.kts
```

- `MainActivity.kt` contient l’interface, les onglets, les dialogues, les autorisations et le chargement de la bibliothèque.
- `PlaybackService.kt` gère la lecture, la session multimédia, les effets audio, le minuteur et la notification.
- `Utils.kt` contient les utilitaires pour les dossiers, les pochettes, les paroles, les playlists, les favoris et les statistiques.
- `Widget.kt` fournit le widget de l’écran d’accueil.

## Licence

Ce projet est distribué sous licence MIT. Consultez le fichier [LICENSE](LICENSE) pour obtenir le texte complet.
