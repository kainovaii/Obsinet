package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Gateway;

@Repository
public class GatewayRepository extends BaseRepository<Gateway>
{
    public GatewayRepository()
    {
        super(Gateway.class);
    }

    public Gateway findByPrefix(long prefixId)
    {
        return findBy("prefix_id", prefixId);
    }

    public Gateway findByHash(String hash)
    {
        return findBy("token_hash", hash);
    }
}
