"""Les mots de passe du corpus (données d'essai, publiques par nature) : ceux des générateurs, et ceux qu'essaie la
garde des polices. Module à part : la garde, en CI, n'installe pas les dépendances des générateurs."""

USER_PW = "motdepasse"
OWNER_PW = "proprietaire"
NON_ASCII_PW = "été€2026"
PASSWORDS = ("", USER_PW, NON_ASCII_PW, OWNER_PW)  # ceux qu'essaie la garde des polices
