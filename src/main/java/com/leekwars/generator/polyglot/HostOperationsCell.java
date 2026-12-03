package com.leekwars.generator.polyglot;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Cellule native ou l'hote tient ses operations du tour pour l'instrument de l'isolate, qui en deduit la
 * limite du compte (cf StatementCounter, commande "attach"). L'ecrire apres chaque appel de l'API de
 * combat coute une ecriture memoire, la ou execute("host") traversait la frontiere de l'isolate.
 *
 * <p>L'isolate lit a cette adresse tant que son contexte vit : une cellule n'est jamais rendue au
 * systeme, et ne revient au pool qu'une fois ce contexte ferme (cf PolyglotSandbox).
 */
final class HostOperationsCell {

	private static final ConcurrentLinkedQueue<MemorySegment> FREE = new ConcurrentLinkedQueue<>();

	private final MemorySegment segment;
	/**
	 * Rendue au pool : une IA restee en main apres la fermeture de son sandbox n'y ecrit plus (un autre combat
	 * la tient peut-etre). Ecrite et lue sur le fil du combat, qui ferme aussi le sandbox.
	 */
	private boolean released;

	private HostOperationsCell(MemorySegment segment) {
		this.segment = segment;
	}

	static HostOperationsCell acquire() {
		MemorySegment segment = FREE.poll();
		return new HostOperationsCell(segment != null ? segment : Arena.global().allocate(StatementCounter.HOST_OFFSET + Long.BYTES, Long.BYTES));
	}

	void release() {
		released = true;
		FREE.add(segment);
	}

	long address() {
		return segment.address();
	}

	void write(long hostOperations) {
		if (!released) {
			segment.set(ValueLayout.JAVA_LONG, StatementCounter.HOST_OFFSET, hostOperations);
		}
	}
}
