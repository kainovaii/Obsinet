package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Invite;

@Repository
public class InviteRepository extends BaseRepository<Invite>
{
    public InviteRepository()
    {
        super(Invite.class);
    }

    public Invite findByClient(long clientId)
    {
        return findBy("client_id", clientId);
    }

    public Invite findByHash(String hash)
    {
        return findBy("token_hash", hash);
    }
}
