package test;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;

import leekscript.runner.LeekRunException;

/**
 * Tests d'attaque (audit securite) : confirme que le sandbox bloque l'evasion hote ET que le
 * determinisme tient face a une IA hostile (l'invariant central : un combat doit se rejouer a
 * l'identique pour une seed donnee). Les IA ici sont adversariales.
 */
public class TestPolyglotSecurity extends FightTestBase {

	private Leek leek1;
	private Leek leek2;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "Sec1");
		leek2 = defaultLeek(2, "Sec2");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	private PolyglotEntityAI ai(PolyglotSandbox sb, String lang, String src, long seed) {
		PolyglotEntityAI ai = new PolyglotEntityAI(lang, src, sb);
		ai.setEntity(leek1);
		ai.setLogs(new LeekLog(farmerLog, leek1));
		ai.setFight(fight);
		ai.getRandom().seed(seed);
		return ai;
	}

	/** Meme seed -> meme resultat, seed differente -> resultat different. Renvoie le tirage de la seed 5. */
	private Object assertSeedDeterministic(PolyglotSandbox sb, String lang, String src) throws Exception {
		Object ra = ai(sb, lang, src, 5).runIA();
		Assert.assertEquals("meme seed -> meme tirage : " + src, ra, ai(sb, lang, src, 5).runIA());
		Assert.assertNotEquals("seed differente -> tirage different : " + src, ra, ai(sb, lang, src, 6).runIA());
		return ra;
	}

	private void assertThrows(PolyglotEntityAI ai) throws Exception {
		try {
			ai.runIA();
			Assert.fail("l'attaque aurait du echouer (acces refuse)");
		} catch (LeekRunException e) {
			// attendu : l'acces interdit remonte en erreur d'IA
		}
	}

	// ---------- Evasion hote : doit etre bloquee ----------

	@Test
	public void jsHostClassLookupUnavailable() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Java n'est pas expose (controle par allowAllAccess(false)).
			Assert.assertEquals("undefined", ai(sb, "js", "typeof Java", 1).runIA());
			assertThrows(ai(sb, "js", "Java.type('java.lang.System').exit(1)", 1));
		}
	}

	@Test
	public void pythonProcessAndFsBlocked() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			assertThrows(ai(sb, "python", "import subprocess\nsubprocess.run(['echo', 'pwned'])\n", 1));
			assertThrows(ai(sb, "python", "open('/etc/passwd').read()", 1));
			assertThrows(ai(sb, "python", "import os\nos.system('echo pwned')\n", 1));
		}
	}

	// ---------- Determinisme : doit tenir face a une IA hostile ----------

	@Test
	public void jsMathRandomIsFrozenAndSeeded() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Tentative de reecraser Math.random : doit etre ignoree (gele), et rester seede.
			String src = "function turn(){ try { Math.random = function(){ return 0.999; }; } catch(e){} return Math.random(); }";
			double ra = ((Number) assertSeedDeterministic(sb, "js", src)).doubleValue();
			Assert.assertNotEquals("la reassignation de Math.random doit etre ignoree (gele)", 0.999, ra, 0.0);
		}
	}

	@Test
	public void jsWallClockIsFixed() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(0L, ((Number) ai(sb, "js", "Date.now()", 1).runIA()).longValue());
			Assert.assertEquals(0L, ((Number) ai(sb, "js", "new Date().getTime()", 1).runIA()).longValue());
			// #4006 leak via .constructor : new Date().constructor / Date.prototype.constructor pointaient
			// sur le Date d'origine -> doivent maintenant renvoyer l'horloge figee, pas l'heure reelle.
			Assert.assertEquals(0L, ((Number) ai(sb, "js", "new Date().constructor.now()", 1).runIA()).longValue());
			Assert.assertEquals(0L, ((Number) ai(sb, "js", "Date.prototype.constructor.now()", 1).runIA()).longValue());
			Assert.assertEquals(0L, ((Number) ai(sb, "js", "new (new Date().constructor)().getTime()", 1).runIA()).longValue());
			// Intl.DateTimeFormat sans date : horloge figee, dans le fuseau fixe du contexte (UTC)
			Assert.assertEquals("1970", ai(sb, "js", "new Intl.DateTimeFormat('en', {year: 'numeric', timeZone: 'UTC'}).format()", 1).runIA());
			Assert.assertEquals("1970", ai(sb, "js", "new Intl.DateTimeFormat('en', {year: 'numeric', timeZone: 'UTC'}).formatToParts()[0].value", 1).runIA());
			Assert.assertEquals("1970", ai(sb, "js", "var f = new Intl.DateTimeFormat('en', {year: 'numeric', timeZone: 'UTC'}).format; f()", 1).runIA());
			Assert.assertEquals("1/1/1970", ai(sb, "js", "new Intl.DateTimeFormat('en-US').format()", 1).runIA());
			// Une date donnee reste formatee telle quelle
			Assert.assertEquals("2001", ai(sb, "js", "new Intl.DateTimeFormat('en', {year: 'numeric', timeZone: 'UTC'}).format(new Date(Date.UTC(2001, 5, 1)))", 1).runIA());
		}
	}

	@Test
	public void pythonOsEntropyIsDeterministic() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Le vecteur CRITICAL : os.urandom doit etre re-route vers un PRNG seede.
			String src = "def turn():\n    import os\n    return os.urandom(8).hex()\n";
			assertSeedDeterministic(sb, "python", src);
		}
	}

	@Test
	public void pythonNoArgSeedStaysDeterministic() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// random.seed() sans argument ne doit PAS re-seeder depuis l'entropie OS.
			String src = "def turn():\n    import random\n    random.seed()\n    return random.random()\n";
			Object ra = ai(sb, "python", src, 5).runIA();
			Object rb = ai(sb, "python", src, 5).runIA();
			Assert.assertEquals(((Number) ra).doubleValue(), ((Number) rb).doubleValue(), 0.0);
		}
	}

	@Test
	public void randomStreamsAreUnchanged() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Valeurs figees : toute retouche des gardes qui deplace un tirage change les combats rejoues.
			Assert.assertEquals("[0.016285143319398454, 0.9226703770041715, 292189711, '04efecb145078919']", ai(sb, "python",
				"import random, os\nrandom.seed()\nstr([random.random(), random.random(), random.randint(0, 10**9), os.urandom(8).hex()])", 5).runIA());
			Assert.assertEquals("0.730519863614471,0.08825840967622589", ai(sb, "js", "[Math.random(), Math.random()].join(',')", 5).runIA());
		}
	}

	@Test
	public void pythonFreshRandomInstancesAreDeterministic() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Une instance neuve sans graine se seedait depuis l'entropie OS (hors os.urandom).
			assertSeedDeterministic(sb, "python", "import random\nrandom.Random().random()");
			assertSeedDeterministic(sb, "python", "import random\nrandom.SystemRandom().random()");
			assertSeedDeterministic(sb, "python", "import random\nr = random.Random(1)\nr.seed()\nr.random()");
			// Le garde ne relit pas le nom global random, que le joueur rebinde
			assertSeedDeterministic(sb, "python", "from random import random, Random\nRandom().random()");
		}
	}

	@Test
	public void pythonEntropyAliasesAreDeterministic() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// random et posix gardent leur propre reference a la source OS
			assertSeedDeterministic(sb, "python", "import random\nrandom._urandom(8).hex()");
			assertSeedDeterministic(sb, "python", "import posix\nposix.urandom(8).hex()");
			// Classe C de base, publiee gardee dans son module
			assertSeedDeterministic(sb, "python", "import _random\n_random.Random().random()");
			assertSeedDeterministic(sb, "python", "import _random\nr = _random.Random(1)\nr.seed()\nr.random()");
			// Avec une graine, elle tire comme random.Random
			Assert.assertEquals(ai(sb, "python", "import random\nrandom.Random(42).random()", 5).runIA(),
				ai(sb, "python", "import _random\n_random.Random(42).random()", 5).runIA());
			Assert.assertEquals("Random", ai(sb, "python", "import _random\n_random.Random.__name__", 5).runIA());
			Assert.assertEquals("True True True", ai(sb, "python", "import random, _random\n"
				+ "f'{isinstance(random.Random(), _random.Random)} {issubclass(random.Random, _random.Random)} {isinstance(_random.Random(), _random.Random)}'", 5).runIA());
		}
	}

	@Test
	public void jsFinalizationIsDeterministic() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// La cible d'une WeakRef vivante n'est jamais ramassee : deref() ne depend pas du GC
			Assert.assertEquals("7,true", ai(sb, "js",
				"var w = new WeakRef({v: 7}); var a = []; for (var i = 0; i < 2e5; i++) a.push({i: i}); a = null;"
				+ "w.deref().v + ',' + (w instanceof WeakRef && WeakRef.prototype.constructor === WeakRef)", 1).runIA());
			Assert.assertEquals("TypeError", ai(sb, "js", "try { new WeakRef(1); 'ok' } catch (e) { e.name }", 1).runIA());
			Assert.assertEquals("TypeError", ai(sb, "js", "try { WeakRef({}); 'ok' } catch (e) { e.name }", 1).runIA());
			// register valide toujours ses arguments ; les rappels ne partent pas
			Assert.assertEquals("TypeError,ok", ai(sb, "js",
				"var r = new FinalizationRegistry(function(){}); var e; try { r.register(1, 2) } catch (x) { e = x.name }"
				+ "r.register({}, 3); e + ',ok'", 1).runIA());
		}
	}

	// ---------- Plomberie interne : invisible du joueur ----------
	// Sauf __lw_real (miroir reecrit par l'hote a chaque appel) et, en JS seulement, __lw_counter
	// (scelle en lecture seule ; le prelude Python le supprime).

	@Test
	public void jsInternalHooksNotExposed() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals("", ai(sb, "js",
				"Object.getOwnPropertyNames(globalThis).filter(function(n){return n.indexOf('__lw')===0&&n!=='__lw_real'&&n!=='__lw_counter';}).sort().join(',')", 1).runIA());
		}
	}

	@Test
	public void pythonInternalNamesNotExposed() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals("", ai(sb, "python",
				"','.join(sorted(n for n in globals() if n.lower().startswith(('_lw', '__lw')) and n != '__lw_real'))", 1).runIA());
		}
	}

	@Test
	public void pythonWallClockIsFixed() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(0.0, ((Number) ai(sb, "python", "import time\ntime.time()", 1).runIA()).doubleValue(), 0.0);
			Assert.assertEquals("2020-01-01 00:00:00",
				ai(sb, "python", "import datetime\nstr(datetime.datetime.now())", 1).runIA());
			// #4006 les variantes _ns / gmtime / localtime n'etaient pas figees.
			Assert.assertEquals(0L, ((Number) ai(sb, "python", "import time\ntime.time_ns()", 1).runIA()).longValue());
			Assert.assertEquals(0L, ((Number) ai(sb, "python", "import time\ntime.monotonic_ns()", 1).runIA()).longValue());
			Assert.assertEquals(2020L, ((Number) ai(sb, "python", "import time\ntime.gmtime().tm_year", 1).runIA()).longValue());
			Assert.assertEquals(2020L, ((Number) ai(sb, "python", "import time\ntime.localtime().tm_year", 1).runIA()).longValue());
			// Le temps processeur depend de la charge du worker : fige aussi.
			Assert.assertEquals(0L, ((Number) ai(sb, "python", "import time\ntime.process_time_ns()", 1).runIA()).longValue());
			Assert.assertEquals(0L, ((Number) ai(sb, "python", "import time\ntime.thread_time_ns()", 1).runIA()).longValue());
			Assert.assertEquals(0.0, ((Number) ai(sb, "python", "import time\ntime.process_time()", 1).runIA()).doubleValue(), 0.0);
			Assert.assertEquals(0.0, ((Number) ai(sb, "python", "import time\ntime.thread_time()", 1).runIA()).doubleValue(), 0.0);
			// Formatage et datetime sans date : horloge figee aussi
			Assert.assertEquals("2020", ai(sb, "python", "import time\ntime.strftime('%Y')", 1).runIA());
			Assert.assertEquals("2001", ai(sb, "python", "import time\ntime.strftime('%Y', (2001, 1, 1, 0, 0, 0, 0, 1, 0))", 1).runIA());
			Assert.assertTrue(((String) ai(sb, "python", "import time\ntime.ctime()", 1).runIA()).endsWith("2020"));
			Assert.assertTrue(((String) ai(sb, "python", "import time\ntime.asctime()", 1).runIA()).endsWith("2020"));
			Assert.assertTrue(((String) ai(sb, "python", "import time as t\ntime = 0\nt.ctime(0)", 1).runIA()).endsWith("2020"));
			Assert.assertEquals("2020-01-01", ai(sb, "python", "import datetime\nstr(datetime.date.today())", 1).runIA());
			Assert.assertEquals(true, ai(sb, "python", "import datetime\nisinstance(datetime.datetime.now(), datetime.date)", 1).runIA());
			Assert.assertEquals("2020-01-01 2020-01-01", ai(sb, "python", "import datetime\nstr(type(datetime.date.today()).today()) + ' ' + str(datetime.date.min.today())", 1).runIA());
			Assert.assertEquals("2020-01-01 00:00:00", ai(sb, "python", "from datetime import date, datetime\nstr(datetime.now())", 1).runIA());
			Assert.assertEquals("bloque", ai(sb, "python", "try:\n    import _datetime\n    r = str(_datetime.date.today())\nexcept ImportError:\n    r = 'bloque'\nr", 1).runIA());
		}
	}
}
