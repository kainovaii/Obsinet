package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateInvitesTable extends Migration
{
    @Override
    public void up()
    {
        createTable("invites", table -> {
            table.id();
            table.bigInteger("client_id").notNull().unique();
            table.string("token_hash").notNull().unique();
            table.bigInteger("expires_at").notNull();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("invites");
    }
}
