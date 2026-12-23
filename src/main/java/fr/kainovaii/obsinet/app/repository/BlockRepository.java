package fr.kainovaii.obsinet.app.repository;

import com.obsidian.core.database.orm.repository.BaseRepository;
import com.obsidian.core.di.annotations.Repository;
import fr.kainovaii.obsinet.app.models.Block;

@Repository
public class BlockRepository extends BaseRepository<Block>
{
    public BlockRepository()
    {
        super(Block.class);
    }
}
