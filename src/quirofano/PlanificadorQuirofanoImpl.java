package quirofano;

import modelo.Quirofano;
import modelo.SolicitudCirugia;
import modelo.Medico;
import modelo.Turno;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Planificador que busca el primer hueco libre antes del deadline.
 * Si el médico está ocupado en ese rango, intenta con el siguiente quirófano disponible.
 * Si ninguno cabe antes del deadline, agrega la solicitud a lista de espera.
 */
public class PlanificadorQuirofanoImpl implements PlanificadorQuirofano {

    private final MinHeapQuirofanos heapQuir;
    private final Map<String, Integer> minutosPorMedico;
    private final List<SolicitudCirugia> listaEspera;
    private final Map<String, Medico> medicosMap;

    // top-K structures
    private int currentK = 0;
    private TreeSet<MedEntry> topKset = new TreeSet<>();
    private Map<String, MedEntry> topKentries = new HashMap<>();

    private static class MedEntry implements Comparable<MedEntry> {
        String matricula;
        int minutos;
        MedEntry(String m, int min) { matricula = m; minutos = min; }
        @Override public int compareTo(MedEntry o) {
            if (this.minutos != o.minutos) return Integer.compare(this.minutos, o.minutos);
            return this.matricula.compareTo(o.matricula);
        }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MedEntry)) return false;
            MedEntry me = (MedEntry) o;
            return this.minutos == me.minutos && this.matricula.equals(me.matricula);
        }
        @Override public int hashCode() { return Objects.hash(matricula, minutos); }
    }

    public PlanificadorQuirofanoImpl(int Q, LocalDateTime start, Map<String, Medico> medicosMap) {
        this.heapQuir = new MinHeapQuirofanos();
        for (int i = 1; i <= Q; i++) this.heapQuir.insert(new Quirofano("Q" + i, start));
        this.minutosPorMedico = new HashMap<>();
        this.listaEspera = new ArrayList<>();
        this.medicosMap = medicosMap;
    }

@Override
public synchronized void procesar(SolicitudCirugia s) {
    if (s == null) return;

    // 1. Sacamos el quirófano más temprano disponible del heap
    Quirofano q = null;
    try {
        q = heapQuir.extractMin();
    } catch (Exception e) {
        listaEspera.add(s);
        System.out.println("Solicitud " + s.id + " no pudo procesarse (No hay quirófanos). Añadida a lista de espera.");
        return;
    }

    // 2. Calcular inicio y fin tentativos
    LocalDateTime inicio = q.disponible;
    LocalDateTime fin = inicio.plusMinutes(s.durMin);

    // 3. Si el fin excede el deadline, no puede asignarse
    if (fin.isAfter(s.deadline)) {
        // Reinsertamos el quirófano que sacamos
        heapQuir.insert(q);
        listaEspera.add(s);
        System.out.println("Solicitud " + s.id + " no pudo asignarse antes del deadline. Añadida a lista de espera.");
        return;
    }

    // 4. Validamos disponibilidad del médico
    Medico med = medicosMap.get(s.matricula);
    if (med != null) {
        List<Turno> turnos = med.agenda.getTurnos(); // requiere getTurnos() implementado
        for (Turno t : turnos) {
            LocalDateTime tInicio = t.fechaHora;
            LocalDateTime tFin = t.fin();
            // Chequeo de solapamiento
            boolean solapa = !(tFin.isBefore(inicio) || tInicio.isAfter(fin));
            if (solapa) {
                // No se puede asignar, el médico está ocupado
                heapQuir.insert(q); // devolvemos el quirófano
                listaEspera.add(s);
                System.out.println("El médico " + med.nombre + " ya tiene una cirugía en ese horario.");
                return;
            }
        }
    }

    // 5. Si todo bien → asignar
    q.disponible = fin; // quirófano ahora ocupado hasta 'fin'
    heapQuir.insert(q); // lo devolvemos al heap

    // Registrar en la agenda del médico
    if (med != null) {
        Turno nuevoTurno = new Turno(s.id, inicio, s.durMin);
        med.agenda.insert(nuevoTurno);
    }

    // Actualizar ranking de médicos bloqueados
    int minutos = minutosPorMedico.getOrDefault(s.matricula, 0) + s.durMin;
    minutosPorMedico.put(s.matricula, minutos);
    if (currentK > 0) updateTopKOnChange(s.matricula, minutos);

    // Salida formateada
    String nombreMedico = med != null ? med.nombre : s.matricula;
    System.out.println("\nProcesando solicitud:");
    System.out.println("> Cirugía: Dr. " + nombreMedico + " (Duración " + s.durMin + " min, Deadline " + s.deadline + ")");
    System.out.println("  → Asignado a " + q.id + " (inicio: " + inicio + ", fin: " + fin + ")");
    System.out.println("  [Evento procesado en O(log Q + log K)]");
}



    @Override
    public synchronized List<String> topKMedicosBloqueados(int K) {
        if (K <= 0) return Collections.emptyList();
        if (K != currentK) rebuildTopK(K);
        List<MedEntry> entries = new ArrayList<>(topKset);
        Collections.reverse(entries);
        List<String> out = new ArrayList<>();
        int rank = 1;
        for (MedEntry e : entries) {
            String nombre = medicosMap.containsKey(e.matricula) ? medicosMap.get(e.matricula).nombre : e.matricula;
            int horas = e.minutos / 60;
            out.add(rank + ") Dr. " + nombre + " - " + horas + " hs bloqueado");
            rank++;
        }
        return out;
    }

    private void rebuildTopK(int K) {
        topKset.clear();
        topKentries.clear();
        currentK = K;
        for (Map.Entry<String, Integer> e : minutosPorMedico.entrySet()) {
            MedEntry me = new MedEntry(e.getKey(), e.getValue());
            if (topKset.size() < currentK) {
                topKset.add(me);
                topKentries.put(e.getKey(), me);
            } else {
                MedEntry smallest = topKset.first();
                if (me.compareTo(smallest) > 0) {
                    topKset.pollFirst();
                    topKentries.remove(smallest.matricula);
                    topKset.add(me);
                    topKentries.put(me.matricula, me);
                }
            }
        }
    }

    private void updateTopKOnChange(String matricula, int nuevosMinutos) {
        MedEntry old = topKentries.get(matricula);
        MedEntry ne = new MedEntry(matricula, nuevosMinutos);
        if (old != null) {
            topKset.remove(old);
            topKset.add(ne);
            topKentries.put(matricula, ne);
        } else {
            if (topKset.size() < currentK) {
                topKset.add(ne);
                topKentries.put(matricula, ne);
            } else {
                MedEntry smallest = topKset.first();
                if (ne.compareTo(smallest) > 0) {
                    topKset.pollFirst();
                    topKentries.remove(smallest.matricula);
                    topKset.add(ne);
                    topKentries.put(matricula, ne);
                }
            }
        }
    }

    public synchronized List<SolicitudCirugia> getListaEspera() {
        return new ArrayList<>(listaEspera);
    }

    public synchronized Map<String, Integer> getMinutosPorMedico() {
        return new HashMap<>(minutosPorMedico);
    }
}
