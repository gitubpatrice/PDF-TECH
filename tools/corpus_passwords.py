"""Les mots de passe du corpus (données d'essai, publiques par nature) : ceux des générateurs, et ceux qu'essaie la
garde des polices. Module à part : la garde, en CI, n'installe pas les dépendances des générateurs."""

USER_PW = "motdepasse"
OWNER_PW = "proprietaire"
NON_ASCII_PW = "été€2026"
PASSWORDS = ("", USER_PW, NON_ASCII_PW, OWNER_PW)  # ceux qu'essaie la garde des polices
TABS_PW = "mot\tde\tpasse"  # deux tabulations : admises en R2 à R4, refusées par SASLprep (RFC 4013)
LONG_USER_PW = "un-mot-de-passe-utilisateur-de-40-octets"  # en R2 à R4, /O n'en garde que 32 octets
