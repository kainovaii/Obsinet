package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Tunnel;

@Repository
public class TunnelRepository extends BaseRepository<Tunnel>
{
    public TunnelRepository()
    {
        super(Tunnel.class);
    }

    public Tunnel findByPrefix(long prefixId)
    {
        return findBy("prefix_id", prefixId);
    }
}
