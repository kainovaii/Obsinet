package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsinet.app.models.Job;
import fr.kainovaii.obsinet.app.repository.JobRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Collects the steps of one change on the router, then saves them in a single row.
 */
public class JobLog
{
    private static final JobRepository JOBS = new JobRepository();

    private final String title;
    private final List<String> lines = new ArrayList<>();

    public JobLog(String title)
    {
        this.title = title;
    }

    public void step(String line) { lines.add(line); }

    public void done() { save("DONE"); }

    public void failed(String reason)
    {
        lines.add("failed: " + reason);
        save("FAILED");
    }

    public static List<Job> latest(int count)
    {
        return DB.withConnection(JOBS::findAll).stream()
                .sorted(Comparator.comparing(Job::getId).reversed())
                .limit(count)
                .toList();
    }

    /**
     * Latest changes made for a client, on any of its machines.
     */
    public static List<Job> of(String client, int count)
    {
        return latest(Integer.MAX_VALUE).stream().filter(j -> concerns(j.getTitle(), client)).limit(count).toList();
    }

    static boolean concerns(String title, String client)
    {
        String label = title.replaceFirst("^(Create tunnel|New key for|Remove tunnel|Open inbound for|Close inbound for|Suspend|Resume) ", "");
        return label.equals(client) || label.startsWith(client + " / ");
    }

    private void save(String status)
    {
        DB.withTransaction(() -> {
            Job job = new Job();
            job.set("title", title);
            job.set("status", status);
            job.set("log", String.join("\n", lines));
            return job.saveIt();
        });
    }
}
