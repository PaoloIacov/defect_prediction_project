package jira;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import config.Configuration;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Facade semplificata verso le API REST di JIRA (Apache JIRA, accesso anonimo).
 *
 * Responsabilità:
 * 1. Recuperare le versioni rilasciate di un progetto, con filtraggio e
 * ordinamento.
 * 2. Recuperare i ticket Bug risolti con le loro Affected Versions.
 *
 * Non gestisce autenticazione (i progetti Apache JIRA sono pubblici).
 * Non ha logiche di retry (semplificazione voluta).
 */
public class JiraClient {

    private static final Logger logger = LoggerFactory.getLogger(JiraClient.class);
    private static final int PAGE_SIZE = 100;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // HttpClient con soli timeout di base — nessun retry handler
    private final CloseableHttpClient httpClient;

    public JiraClient() {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(30_000) // 30s per stabilire la connessione
                .setSocketTimeout(30_000) // 30s per ricevere i dati
                .build();

        this.httpClient = HttpClients.custom()
                .setDefaultRequestConfig(requestConfig)
                .build();
    }

    // -------------------------------------------------------------------------
    // API pubblica
    // -------------------------------------------------------------------------

    /**
     * Recupera tutte le versioni RILASCIATE del progetto che hanno una data valida,
     * ordinate cronologicamente dalla più vecchia alla più recente.
     *
     * Endpoint: GET /rest/api/2/project/{projectKey}/versions
     *
     */
    public List<Release> fetchReleasesWithDate(String projectKey) throws JiraException {
        String url = Configuration.JIRA_URL + "/rest/api/2/project/" + projectKey + "/versions";
        logger.info("Recupero versioni da: {}", url);

        JsonNode versionsArray = getJson(url);

        if (!versionsArray.isArray()) {
            throw new JiraException("Risposta inattesa per le versioni del progetto: non è un array JSON");
        }

        List<Release> releases = new ArrayList<>();

        for (JsonNode version : versionsArray) {
            // Saltiamo le versioni non ancora rilasciate
            boolean released = version.path("released").asBoolean(false);
            if (!released)
                continue;

            // Saltiamo le versioni senza data di rilascio
            String rawDate = version.path("releaseDate").asText(null);
            if (rawDate == null || rawDate.isBlank())
                continue;

            LocalDate releaseDate;
            try {
                releaseDate = LocalDate.parse(rawDate); // formato ISO: "2014-09-02"
            } catch (DateTimeParseException e) {
                logger.warn("Data non parsabile per versione '{}': {} — saltata", version.path("name").asText(),
                        rawDate);
                continue;
            }

            String name = version.path("name").asText(null);
            String id = version.path("id").asText(null);
            if (name == null || id == null)
                continue;

            releases.add(new Release(id, name, releaseDate));
        }

        // Ordine cronologico: dalla più vecchia alla più recente
        releases.sort((a, b) -> a.releaseDate().compareTo(b.releaseDate()));

        logger.info("Trovate {} release valide per il progetto {}", releases.size(), projectKey);
        return releases;
    }

    /**
     * Recupera tutti i ticket di tipo Bug, con stato Closed/Resolved e risoluzione
     * Fixed,
     * comprensivi delle loro Affected Versions (campo "versions" nel JSON di JIRA).
     *
     * Usa la paginazione JIRA (maxResults=100, startAt incrementale).
     *
     * @param projectKey chiave del progetto JIRA (es. "ZOOKEEPER")
     * @return lista immutabile di BugTicket
     * @throws JiraException se la chiamata HTTP fallisce o il JSON è malformato
     */
    public List<BugTicket> fetchResolvedBugTickets(String projectKey) throws JiraException {
        // JQL: tutti i bug chiusi con risoluzione "Fixed"
        String jql = String.format(
                "project = %s AND issuetype = Bug AND status in (Closed, Resolved) AND resolution = Fixed",
                projectKey);

        List<BugTicket> tickets = new ArrayList<>();
        int startAt = 0;
        int total;

        do {
            String url = String.format(
                    "%s/rest/api/2/search?jql=%s&fields=key,versions,fixVersions,created,resolutiondate,assignee&maxResults=%d&startAt=%d",
                    Configuration.JIRA_URL,
                    jql.replace(" ", "%20"), // encoding minimale per la URL
                    PAGE_SIZE,
                    startAt);

            logger.debug("Fetch ticket bug: startAt={}", startAt);
            JsonNode response = getJson(url);

            total = response.path("total").asInt(0);
            JsonNode issues = response.path("issues");

            for (JsonNode issue : issues) {
                String key = issue.path("key").asText(null);
                if (key == null || key.isBlank())
                    continue;

                // Affected Versions (campo "versions")
                Set<String> affectedVersions = new LinkedHashSet<>();
                for (JsonNode v : issue.path("fields").path("versions")) {
                    String vName = v.path("name").asText(null);
                    if (vName != null && !vName.isBlank())
                        affectedVersions.add(vName);
                }

                // Fix Version (campo "fixVersions") — prima occorrenza
                String fixVersion = null;
                JsonNode fixVersions = issue.path("fields").path("fixVersions");
                if (fixVersions.isArray() && !fixVersions.isEmpty()) {
                    fixVersion = fixVersions.get(0).path("name").asText(null);
                }

                // Data apertura ticket (campo "created") — per Proportion
                String rawCreated = issue.path("fields").path("created").asText(null);
                LocalDate openingDate = null;
                if (rawCreated != null && rawCreated.length() >= 10) {
                    try {
                        openingDate = LocalDate.parse(rawCreated.substring(0, 10));
                    } catch (DateTimeParseException e) {
                        logger.warn("Data apertura non parsabile per ticket {}: {}", key, rawCreated);
                    }
                }

                // Data risoluzione ticket (campo "resolutiondate") — per l'euristica SZZ
                String rawResolved = issue.path("fields").path("resolutiondate").asText(null);
                LocalDate resolutionDate = null;
                if (rawResolved != null && rawResolved.length() >= 10) {
                    try {
                        resolutionDate = LocalDate.parse(rawResolved.substring(0, 10));
                    } catch (DateTimeParseException e) {
                        logger.warn("Data risoluzione non parsabile per ticket {}: {}", key, rawResolved);
                    }
                }

                // Sviluppatore assegnato (campo "assignee") — per l'euristica SZZ
                String assignee = null;
                JsonNode assigneeNode = issue.path("fields").path("assignee");
                if (!assigneeNode.isMissingNode() && !assigneeNode.isNull()) {
                    assignee = assigneeNode.path("displayName").asText(assigneeNode.path("name").asText(null));
                }

                tickets.add(new BugTicket(key, List.copyOf(affectedVersions), fixVersion, openingDate, resolutionDate, assignee));
            }

            startAt += PAGE_SIZE;

        } while (startAt < total);

        logger.info("Recuperati {} ticket Bug risolti per il progetto {}", tickets.size(), projectKey);
        return List.copyOf(tickets);
    }

    // -------------------------------------------------------------------------
    // Metodo interno: esegue la GET e restituisce il JsonNode radice
    // -------------------------------------------------------------------------

    private JsonNode getJson(String url) throws JiraException {
        HttpGet request = new HttpGet(url);
        request.setHeader("Accept", "application/json");

        try (CloseableHttpResponse response = httpClient.execute(request)) {
            int statusCode = response.getStatusLine().getStatusCode();
            if (statusCode != 200) {
                throw new JiraException("JIRA ha risposto con status " + statusCode + " per URL: " + url);
            }
            try (InputStream body = response.getEntity().getContent()) {
                return MAPPER.readTree(body);
            }
        } catch (IOException e) {
            throw new JiraException("Errore IO durante la chiamata a JIRA: " + url, e);
        }
    }

    /**
     * Chiude l'HttpClient liberando le risorse di rete.
     * Da chiamare quando il JiraClient non serve più.
     */
    public void close() {
        try {
            httpClient.close();
        } catch (IOException e) {
            logger.warn("Errore nella chiusura dell'HttpClient JIRA", e);
        }
    }
}
