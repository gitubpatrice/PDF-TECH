package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.IInputSource;
import com.pdftech.pdf_tech.engine.client.IJobListener;
import com.pdftech.pdf_tech.engine.client.JobRequest;

// Le service du processus `:pdf`, vu du processus principal (docs/03-ARCHITECTURE.md §3). Il ne sert que les
// processus de cette appli (EngineBinder).
interface IEngineService {
    // Le pid de `:pdf` : le chien de garde l'arrête par lui.
    int pid();

    // Admet la tâche et rend la main aussitôt ; la suite arrive à `listener`. Ne lève jamais : une tâche refusée
    // l'est par `listener.finished`.
    void start(in JobRequest request, IInputSource inputs, IJobListener listener);

    // Annule la tâche `id`, même si son `start` n'est pas encore arrivé ; idempotent.
    oneway void cancel(long id);
}
