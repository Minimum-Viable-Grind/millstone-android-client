return {
    register = function()
        millstone.event.on("app.started", function()
            millstone.log.info("Counter callback restored")
        end)
    end,
    run = function(context)
        local count = millstone.storage.get("runs", 0) + 1
        assert(millstone.storage.set("runs", count))
        local reminder = assert(millstone.reminder.create({
            title = "Review " .. context.title,
            delay = 300,
            fullscreen = false,
            snooze = { 60, 300 }
        }))
        millstone.log.info("Counter run " .. count .. " created reminder " .. reminder)
    end
}
