# Diagnostic

| Symptôme | Vérification |
| --- | --- |
| La caméra est absente dans Android | Activez le point d’accès de la caméra et le Wi-Fi du téléphone. Sur Android 13 ou ultérieur, saisissez son SSID exact dans l’app si vous le connaissez. |
| Android refuse la connexion | Vérifiez le nom du réseau, le mot de passe et la confirmation du système. Rejoignez le réseau depuis les réglages Wi-Fi Android si le téléphone refuse la connexion initiée par l’application. |
| Le Wi-Fi est connecté, mais le catalogue échoue | Vérifiez que le réseau choisi est celui de la dashcam, puis le modèle et l’adresse dans Réglages. Testez le délai réseau si la caméra met du temps à répondre. |
| Le catalogue Mini est vide | Changez le canal ou le type d’enregistrement. La vue initiale affiche les enregistrements normaux du canal avant. |
| Le transfert n’a pas repris | La reprise exige un ETag fort et une plage HTTP vérifiables. Relancez le téléchargement depuis le catalogue lorsque le réseau est revenu. |
| Le lecteur ne lit pas le flux | Vérifiez la liaison Wi-Fi et le mode de la caméra, puis essayez **Réessayer**. Le RTSP intégré utilise le transport TCP et les codecs pris en charge par Media3. |
| La lecture d’un clip ne permet pas de se déplacer | Le fichier et le serveur de la caméra doivent permettre l’accès à une plage de la vidéo. Ouvrez une copie téléchargée si nécessaire. |
| Le changement de mot de passe a coupé la connexion | Attendez que le réseau réapparaisse dans Android. Oubliez l’ancienne connexion au réseau et entrez le nouveau mot de passe. |

## Signaler un problème

Indiquez le modèle précis, le micrologiciel, la version Android, la version de l’application et l’action concernée. Un message d’erreur et des étapes reproductibles suffisent généralement. Retirez les mots de passe et les enregistrements personnels des éléments partagés.

[Accueil](Home.md) · [Tickets](https://github.com/garnajee/dashcam-connector/issues)
