package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.IInputSource;
import com.pdftech.pdf_tech.engine.client.IJobListener;
import com.pdftech.pdf_tech.engine.client.ISessionListener;
import com.pdftech.pdf_tech.engine.client.JobRequest;
import com.pdftech.pdf_tech.engine.client.SessionRequest;

// Le service du processus `:pdf`, vu du processus principal (docs/03-ARCHITECTURE.md §3). Il ne sert que les
// processus de cette appli (EngineBinder).
interface IEngineService {
    // Le pid de `:pdf` : le chien de garde l'arrête par lui.
    int pid();

    // Admet la tâche et rend la main aussitôt ; la suite arrive à `listener`. Ne lève jamais : une tâche refusée
    // l'est par `listener.finished`. Synchrone : le client n'annule qu'après son retour.
    void start(in JobRequest request, IInputSource inputs, IJobListener listener);

    // Annule la tâche `id`, ou l'ouverture de session `id` ; sans effet sur ce qui est fini ou inconnu. Idempotent.
    oneway void cancel(long id);

    // Admet l'ouverture d'une session (D-062, B) et rend la main aussitôt ; la suite arrive à `listener`, qui est
    // aussi le jeton du client. Ne lève jamais. Synchrone, comme `start`.
    void openSession(in SessionRequest request, IInputSource inputs, ISessionListener listener);
}
