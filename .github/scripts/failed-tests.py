"""Tests en échec d'un `gradle test`, à relancer une fois en CI.

    python3 -I .github/scripts/failed-tests.py <dossier des rapports XML> <motif de classe> <maximum>

Écrit sur la sortie un argument `--tests <classe>.<méthode>` par test en échec, et sort en 0. Sort
en 1, sans rien écrire, s'il ne faut rien relancer : aucun test en échec (la compilation a échoué,
ou une JVM est tombée), plus de <maximum> échecs, ou un échec hors du motif (fnmatch, nom complet
de la classe). Une casse franche n'est donc jamais relancée, seul un test instable isolé l'est.
"""

import fnmatch
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

reports, pattern, maximum = sys.argv[1], sys.argv[2], int(sys.argv[3])

failed = []
for path in sorted(glob.glob(os.path.join(reports, '*.xml'))):
    for case in ET.parse(path).getroot().iter('testcase'):
        if case.find('failure') is not None or case.find('error') is not None:
            # Nom de méthode sans paramètres ni indice de répétition
            name = re.sub(r'[\[(].*$', '', case.get('name')).strip()
            failed.append((case.get('classname'), name))

if not failed:
    print('aucun test en échec dans les rapports : rien à relancer', file=sys.stderr)
    sys.exit(1)
if len(failed) > maximum:
    print(f'{len(failed)} tests en échec (plus de {maximum}) : pas de relance', file=sys.stderr)
    sys.exit(1)
outside = [c for c, _ in failed if not fnmatch.fnmatchcase(c, pattern)]
if outside:
    print(f'échec hors de {pattern} ({", ".join(sorted(set(outside)))}) : pas de relance', file=sys.stderr)
    sys.exit(1)
for cls, name in dict.fromkeys(failed):
    print(f'--tests\n{cls}.{name}')
