package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Prefix;

import java.util.List;

@Repository
public class PrefixRepository extends BaseRepository<Prefix>
{
    public PrefixRepository()
    {
        super(Prefix.class);
    }

    public List<Prefix> findByBlock(long blockId)
    {
        return findAllBy("block_id", blockId);
    }

    public List<Prefix> findByClient(long clientId)
    {
        return findAllBy("client_id", clientId);
    }
}
