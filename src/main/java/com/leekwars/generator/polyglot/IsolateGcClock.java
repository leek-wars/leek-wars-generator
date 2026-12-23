package com.leekwars.generator.polyglot;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;

import com.leekwars.generator.Log;

/**
 * Temps passe par un isolate en GC, lu de l'hote sans entrer dans l'isolate.
 *
 * <p>Le GC de l'isolate (Serial) tourne sur le thread qui alloue et arrete tous les autres : les combats de cet
 * isolate restent immobiles pendant ses pauses, que les garde-fous de temps de PolyglotEntityAI prenaient pour
 * de l'attente de l'IA. L'instrument de l'image combined-16 donne ce temps (commande "gc" du compteur de l'hote).
 * Un thread par isolate le lit dans un contexte reserve, tant que des executions l'interrogent : elles ne lisent
 * que des valeurs volatiles, sans verrou ni entree dans l'isolate, et le contexte n'est jamais construit sur le
 * temps d'un joueur.
 */
final class IsolateGcClock {

	/** Periode de lecture. */
	private static final long PERIOD_MS = 20;
	/** Une lecture plus longue que ca est arretee par un GC : son temps compte comme tel. */
	private static final long STALLED_READ_NANOS = 2_000_000L;
	/** Delai avant de reconstruire le contexte de lecture apres un echec. */
	private static final long RETRY_MS = 60_000;
	/** Sans execution qui l'interroge depuis ce temps, l'isolate n'est plus lu (worker inactif). */
	private static final long IDLE_NANOS = 1_000_000_000L;
	/** Attente entre deux verifications, au repos. */
	private static final long IDLE_SLEEP_MS = 200;

	private static final Map<String, IsolateGcClock> CLOCKS = new ConcurrentHashMap<>();

	/** Derniere lecture du temps de GC de l'isolate en ns, -1 tant qu'il n'est pas connu. */
	private volatile long lastGcNanos = -1;
	/** System.nanoTime() du debut de la lecture en cours, 0 sans lecture en cours. */
	private volatile long readStartNanos;
	/** Plus grande valeur rendue par {@link #gcNanos}. */
	private final AtomicLong returnedNanos = new AtomicLong(-1);
	/** System.nanoTime() du dernier appel de {@link #gcNanos}, a {@link #IDLE_NANOS} / 4 pres. */
	private volatile long lastQueryNanos = System.nanoTime();

	private IsolateGcClock(String isolate) {
		PolyglotSandbox.daemonFactory("polyglot-gc-clock-" + isolate).newThread(() -> run(isolate)).start();
	}

	/**
	 * Temps de GC de cet isolate en ns, ou -1 s'il n'est pas (encore) connu : la derniere lecture, plus
	 * la duree de la lecture en cours si un GC l'arrete. Le premier appel lance la lecture.
	 */
	static long gcNanos(String isolate) {
		IsolateGcClock clock = CLOCKS.get(isolate); // computeIfAbsent prend un verrou si deux noms partagent une case
		if (clock == null) {
			clock = CLOCKS.computeIfAbsent(isolate, IsolateGcClock::new);
		}
		long now = System.nanoTime();
		if (now - clock.lastQueryNanos > IDLE_NANOS / 4) {
			clock.lastQueryNanos = now; // ecriture partagee par tous les combats : pas a chaque appel
		}
		long gc = clock.lastGcNanos;
		if (gc < 0) {
			return gc;
		}
		long start = clock.readStartNanos;
		if (start != 0 && now - start > STALLED_READ_NANOS) {
			// Lecture arretee : c'est la pause en cours. Monotone : la lecture suivante, si l'arret n'etait pas
			// un GC (thread de lecture preempte), ne fait pas reculer la mesure.
			return clock.returnedNanos.accumulateAndGet(gc + now - start, Math::max);
		}
		return Math.max(gc, clock.returnedNanos.get());
	}
	private void run(String isolate) {
		while (true) {
			Context context = null;
			try {
				context = PolyglotSandbox.isolateContext(isolate, PolyglotSandbox.DEFAULT_MAX_HEAP_MEMORY);
				Value counter = PolyglotSandbox.statementCounterBinding(context);
				if (counter == null) {
					Log.w("IsolateGcClock", "Pas de compteur dans l'isolate " + isolate + " : temps de GC inconnu");
					close(context);
					return;
				}
				while (true) {
					boolean active = System.nanoTime() - lastQueryNanos < IDLE_NANOS;
					if (active) {
						read(context, counter);
					}
					Thread.sleep(active ? PERIOD_MS : IDLE_SLEEP_MS);
				}
			} catch (InterruptedException e) {
				return;
			} catch (UnsupportedOperationException e) {
				// Commande inconnue : image anterieure a combined-16, inutile de reessayer
				Log.w("IsolateGcClock", "Temps de GC de l'isolate " + isolate + " indisponible (image anterieure a combined-16)");
				close(context);
				return;
			} catch (RuntimeException e) {
				// Isolate sature, contexte annule... : temps inconnu, nouvel essai plus tard sur un contexte neuf
				lastGcNanos = -1;
				Log.w("IsolateGcClock", "Lecture du temps de GC de l'isolate " + isolate + " en echec, nouvel essai dans " + RETRY_MS / 1000 + " s : " + e);
				close(context);
				try {
					Thread.sleep(RETRY_MS);
				} catch (InterruptedException interrupted) {
					return;
				}
			}
		}
	}

	private void read(Context context, Value counter) {
		readStartNanos = System.nanoTime();
		try {
			context.resetLimits(); // sandbox.MaxCPUTime est cumulatif : sans ca, le contexte serait annule au bout de 10 min
			lastGcNanos = counter.execute("gc").asLong();
		} finally {
			readStartNanos = 0;
		}
	}

	private static void close(Context context) {
		if (context != null) {
			try {
				context.close(true);
			} catch (Exception ignore) {
				// best effort
			}
		}
	}
}
