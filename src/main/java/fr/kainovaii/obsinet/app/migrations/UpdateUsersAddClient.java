package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class UpdateUsersAddClient extends Migration
{
    @Override
    public void up()
    {
        addColumn("users", "client_id", "INTEGER");
    }

    @Override
    public void down()
    {
        dropColumn("users", "client_id");
    }
}
