// Exemple : se rapproche de l'ennemi le plus proche et tire sur lui.
function turn() {
	const me = Fight.me;
	const enemy = Fight.getNearestEnemy();
	if (!enemy) return;
	if (!me.weapon && me.weapons.length) me.setWeapon(me.weapons[0]);
	me.moveToward(enemy);
	for (let i = 0; i < 4; i++) me.useWeapon(enemy);
}
