package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Opening;

import java.util.List;

@Repository
public class OpeningRepository extends BaseRepository<Opening>
{
    public OpeningRepository()
    {
        super(Opening.class);
    }

    public List<Opening> findByPrefix(long prefixId)
    {
        return findAllBy("prefix_id", prefixId);
    }
}
