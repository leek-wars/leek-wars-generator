# JavaScript, TypeScript and Python AIs

Besides LeekScript, an AI can be written in JavaScript (`.js`, `.mjs`), TypeScript (`.ts`) or
Python (`.py`). The fight rules are the same for every language; only the way the AI talks to the
game changes.

## Structure

The main file defines a `turn()` function, called at each turn of the leek:

```js
function turn() {
	const me = Fight.me;
	const enemy = Fight.getNearestEnemy();
	if (!enemy) return;
	me.moveToward(enemy);
	me.useWeapon(enemy);
}
```

```python
def turn():
    me = Fight.me
    enemy = Fight.getNearestEnemy()
    if enemy is None:
        return
    me.moveToward(enemy)
    me.useWeapon(enemy)
```

- The source is evaluated once at the start of the fight: global variables keep their value from
  one turn to the next.
- `beforeFight()` (before the first turn, e.g. to choose a loadout) and `afterFight()` (after the
  fight) are called when they are defined.
- An AI can be split into several files: ES modules (`import`/`export`) in JavaScript and
  TypeScript, regular imports in Python. Paths are relative to the AI folder.

Examples: [`test/ai/basic.js`](../test/ai/basic.js), [`test/ai/basic.py`](../test/ai/basic.py),
and the scenario [`test/scenario/polyglot.json`](../test/scenario/polyglot.json).

## Game API

The game is exposed as objects, the same in the three languages: `Fight` (`Fight.me` is your
entity), `Entity` and its kinds (`Leek`, `Bulb`, `Turret`…), `Cell`, `Field`, `Weapon`, `Chip`,
`Effect`, `Registers`, `Network`, `Debug`, `System`, `Color`. Objects returned by the API are
read-only. The in-game editor has the full typings (TypeScript declarations, Python stubs).

The standard library is the one of the language: `Math.sqrt` in JavaScript, `math.sqrt`,
`round` and `random` in Python. `Math` only gets the LeekScript functions the language lacks
(`Math.signum`, bit utilities working on 64-bit integers…).

`print()` / `console.log()` and `Debug.log()` write to the fight log.

## Determinism

A fight replayed from its seed gives the same fight:

- `Math.random()` in JavaScript, the `random` module in Python and the game random functions
  draw from the fight seed;
- the clock of the language is frozen (`Date.now()`, `new Date()`, `time.time()`…).

Exceptions, where a replay can differ:

- `System.date`, `System.time` and `System.timestamp` give the real time the fight was
  generated (the same during the whole fight, but another one for a later replay);
- registers (`Registers`) persist from one fight to the next;
- code that depends on garbage collection (`WeakRef`, `FinalizationRegistry` in JavaScript).

Python rounds half to even: `round(2.5)` is `2`, where LeekScript and JavaScript give `3`.

## Limits

- **Operations**: each turn has the same operation budget as in LeekScript
  (`System.operations`, `System.maxOperations`). Statements and expressions of your code are
  counted, as well as the game functions. Going over the budget ends the turn with an error.
- **Memory**: the memory an AI keeps is bounded (`System.usedRAM`, `System.maxRAM`).
- **Time**: a turn that blocks or runs far too long is stopped; an AI stopped this way several
  times in a fight is disabled for the rest of it.
- No access to files (except `System.fileRead` on the AI's own files), network, processes or
  threads.
