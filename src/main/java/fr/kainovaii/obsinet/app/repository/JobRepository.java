package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Job;

@Repository
public class JobRepository extends BaseRepository<Job>
{
    public JobRepository()
    {
        super(Job.class);
    }
}
