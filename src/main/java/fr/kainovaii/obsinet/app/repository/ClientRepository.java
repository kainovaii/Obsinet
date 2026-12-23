package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Client;

@Repository
public class ClientRepository extends BaseRepository<Client>
{
    public ClientRepository()
    {
        super(Client.class);
    }

    public Client findByName(String name)
    {
        return findBy("name", name);
    }
}
