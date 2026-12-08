# Exemple : se rapproche de l'ennemi le plus proche et tire sur lui.
def turn():
    me = Fight.me
    enemy = Fight.getNearestEnemy()
    if enemy is None:
        return
    if me.weapon is None and me.weapons:
        me.setWeapon(me.weapons[0])
    me.moveToward(enemy)
    for _ in range(4):
        me.useWeapon(enemy)
